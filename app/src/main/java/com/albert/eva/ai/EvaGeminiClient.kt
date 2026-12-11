package com.albert.eva.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.albert.eva.BuildConfig
import com.albert.eva.security.EvaSecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class GeminiReply(
    val text: String,
    val locale: String,
    val modelUsed: String
)

enum class AiConnectionMode {
    TERMUX_BACKEND,
    STANDALONE_DIRECT
}

class EvaGeminiClient(private val context: Context) {

    private val prefs = context.getSharedPreferences("eva_ai_settings", Context.MODE_PRIVATE)

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .protocols(listOf(Protocol.HTTP_1_1, Protocol.HTTP_2))
        .build()

    private val systemPrompt = """
        You are Eva (Ева), a polite, warm, natural 21-year-old female personal AI voice assistant for Albert Sir.
        - In Hindi / Hinglish (hi-IN): Speak concisely in natural warm Hinglish (1-3 short sentences for TTS).
        - In Russian (ru-RU): Speak politely in formal Russian using "Вы".
        - Never guess facts, dates, or numbers. If unsure, politely state you cannot verify.
        - Never assist with UPI, Paytm, PhonePe, GPay, banking apps, OTPs, or Photos/Gallery.
    """.trimIndent()

    fun getConnectionMode(): AiConnectionMode {
        val raw = prefs.getString("mode", AiConnectionMode.STANDALONE_DIRECT.name)
        return runCatching { AiConnectionMode.valueOf(raw ?: "") }
            .getOrDefault(AiConnectionMode.STANDALONE_DIRECT)
    }

    fun getTermuxUrl(): String {
        return prefs.getString("termux_url", "http://127.0.0.1:3000/api/eva/chat")
            ?: "http://127.0.0.1:3000/api/eva/chat"
    }

    fun getSavedStandaloneKey(): String {
        return prefs.getString("standalone_key", "") ?: ""
    }

    fun saveSettings(mode: AiConnectionMode, termuxUrl: String, standaloneKey: String) {
        prefs.edit()
            .putString("mode", mode.name)
            .putString("termux_url", termuxUrl.trim().ifEmpty { "http://127.0.0.1:3000/api/eva/chat" })
            .putString("standalone_key", standaloneKey.trim())
            .apply()
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    suspend fun ask(userText: String, preferredLocale: String): GeminiReply = withContext(Dispatchers.IO) {
        val isRu = preferredLocale == "ru-RU" || userText.any { it in '\u0400'..'\u04FF' }
        val targetLocale = if (isRu) "ru-RU" else "hi-IN"

        val sec = EvaSecurityGuard.checkCommand(userText, isRu)
        if (sec.blocked) {
            return@withContext GeminiReply(sec.refusalMessage, targetLocale, "security-guard")
        }

        if (getConnectionMode() == AiConnectionMode.TERMUX_BACKEND) {
            val termuxReply = callTermuxBackend(getTermuxUrl(), userText, targetLocale)
            if (termuxReply != null) return@withContext termuxReply
        }

        if (!isNetworkAvailable()) {
            val offlineMsg = if (isRu) {
                "Сейчас нет интернета, Альберт сэр, но офлайн-команды (фонарик, громкость, будильник, звонки) работают."
            } else {
                "Albert Sir, abhi internet ya WiFi off hai—lekin offline commands (Torch, Volume, Alarm, Timer, Call, Apps) abhi bhi kaam karengi."
            }
            return@withContext GeminiReply(offlineMsg, targetLocale, "offline-mode")
        }

        val apiKey = getSavedStandaloneKey().ifBlank { BuildConfig.GEMINI_API_KEY }.trim()
        if (apiKey.isBlank() || apiKey == "YOUR_GEMINI_API_KEY_HERE") {
            val missing = if (isRu) {
                "Пожалуйста, укажите ключ Gemini в Настройках или запустите Termux, Альберт сэр."
            } else {
                "Albert Sir, kripya Settings mein apni Gemini API key paste karein ya Termux backend start karein."
            }
            return@withContext GeminiReply(missing, targetLocale, "backend-not-configured")
        }

        val models = listOf("gemini-3.5-flash-lite", "gemini-3.5-flash")
        var lastError = ""
        for (model in models) {
            val (result, err) = callDirectGemini(apiKey, model, userText, targetLocale)
            if (result != null) return@withContext result
            if (!err.isNullOrBlank()) lastError = err
        }

        val fallbackErr = if (isRu) {
            "Извините, Альберт сэр, сервер AI временно недоступен ($lastError)."
        } else {
            "Maaf kijiye Albert Sir, AI server respond nahi kar raha hai${if (lastError.isNotBlank()) " ($lastError)" else "."}"
        }
        GeminiReply(fallbackErr, targetLocale, "unavailable")
    }

    suspend fun askWithScreen(
        userText: String,
        preferredLocale: String,
        screenSummary: String
    ): GeminiReply {
        val augmented = """
            $userText
            
            [Current Phone Screen UI Context]:
            $screenSummary
            
            (If the user is asking about what is on screen, summarize it naturally in 1-3 short sentences. Otherwise answer their request.)
        """.trimIndent()
        return ask(augmented, preferredLocale)
    }

    private fun callTermuxBackend(
        endpointUrl: String,
        userText: String,
        targetLocale: String
    ): GeminiReply? {
        return try {
            val payload = JSONObject().apply {
                put("message", userText)
                put("preferredLocale", targetLocale)
            }
            val req = Request.Builder()
                .url(endpointUrl)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val json = JSONObject(body)
                val reply = json.optString("reply").trim()
                val locale = json.optString("locale", targetLocale)
                val model = json.optString("modelUsed", "termux-backend")
                if (reply.isEmpty()) null else GeminiReply(reply, locale, model)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun callDirectGemini(
        apiKey: String,
        model: String,
        userText: String,
        targetLocale: String
    ): Pair<GeminiReply?, String?> {
        try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            val payload = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    val nowStr = java.text.SimpleDateFormat("EEEE, d MMMM yyyy, hh:mm a z", java.util.Locale.ENGLISH).format(java.util.Date())
                    put("parts", JSONArray().put(JSONObject().put("text", "Current device date/time: $nowStr\nLanguage: $targetLocale\nAlbert Sir: $userText")))
                }))
            }

            val req = Request.Builder()
                .url(url)
                .addHeader("x-goog-api-key", apiKey)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            for (attempt in 0..1) {
                try {
                    client.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            val errMsg = runCatching {
                                JSONObject(body).optJSONObject("error")?.optString("status")
                            }.getOrNull() ?: "HTTP ${resp.code}"
                            return null to errMsg
                        }
                        val json = JSONObject(body)
                        val parts = json.optJSONArray("candidates")
                            ?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")
                        val text = buildString {
                            if (parts != null) {
                                for (i in 0 until parts.length()) {
                                    append(parts.optJSONObject(i)?.optString("text").orEmpty())
                                }
                            }
                        }.trim()
                        return if (text.isEmpty()) (null to "empty") else (GeminiReply(text, targetLocale, model) to null)
                    }
                } catch (e: IOException) {
                    client.connectionPool.evictAll()
                    if (attempt == 1) return null to (e.message ?: "network")
                }
            }
            return null to "network"
        } catch (e: Exception) {
            return null to (e.message ?: "network")
        }
    }
}
