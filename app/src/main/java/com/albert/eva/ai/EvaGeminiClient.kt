package com.albert.eva.ai

import android.content.Context
import com.albert.eva.BuildConfig
import com.albert.eva.security.EvaSecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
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
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val systemPrompt = """
        You are Eva (Ева), a polite, warm, natural 21-year-old female personal AI voice assistant for Albert Sir.
        - In Hindi / Hinglish (hi-IN): Speak concisely in natural warm Hinglish (1-2 short sentences for TTS).
        - In Russian (ru-RU): Speak politely in formal Russian using "Вы".
        - Never guess facts, dates, or numbers. If unsure, politely state you cannot verify.
        - Never assist with UPI, Paytm, PhonePe, GPay, banking apps, OTPs, or Photos/Gallery.
    """.trimIndent()

    fun getConnectionMode(): AiConnectionMode {
        val raw = prefs.getString("mode", AiConnectionMode.TERMUX_BACKEND.name)
        return runCatching { AiConnectionMode.valueOf(raw ?: "") }
            .getOrDefault(AiConnectionMode.TERMUX_BACKEND)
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

        val apiKey = getSavedStandaloneKey().ifBlank { BuildConfig.GEMINI_API_KEY }
        if (apiKey.isBlank() || apiKey == "YOUR_GEMINI_API_KEY_HERE") {
            val missing = if (isRu) {
                "Пожалуйста, запустите сервер Termux или укажите ключ в Настройках, Альберт сэр."
            } else {
                "Albert Sir, kripya Termux backend start karein ya Backend Settings mein key paste karein."
            }
            return@withContext GeminiReply(missing, targetLocale, "backend-not-configured")
        }

        val models = listOf("gemini-3.5-flash-lite", "gemini-4-hydrogen")
        for (model in models) {
            val result = callDirectGemini(apiKey, model, userText, targetLocale)
            if (result != null) return@withContext result
        }

        val fallbackErr = if (isRu) {
            "Извините, Альберт сэр, сервер AI временно недоступен."
        } else {
            "Maaf kijiye Albert Sir, AI server abhi respond nahi kar raha hai."
        }
        GeminiReply(fallbackErr, targetLocale, "unavailable")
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
    ): GeminiReply? {
        return try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            val payload = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", "Language: $targetLocale\nAlbert Sir: $userText")))
                }))
            }

            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val json = JSONObject(body)
                val text = json.optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    ?.trim()
                if (text.isNullOrEmpty()) null else GeminiReply(text, targetLocale, model)
            }
        } catch (_: Exception) {
            null
        }
    }
}
