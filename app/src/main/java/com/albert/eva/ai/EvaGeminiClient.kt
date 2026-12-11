package com.albert.eva.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.albert.eva.BuildConfig
import com.albert.eva.config.EvaConfigManager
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class GeminiReply(val text: String, val locale: String, val modelUsed: String)
enum class AiConnectionMode { TERMUX_BACKEND, STANDALONE_DIRECT }

class EvaGeminiClient(private val context: Context) {
    private val prefs = context.getSharedPreferences("eva_ai_settings", Context.MODE_PRIVATE)
    private val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).retryOnConnectionFailure(true).protocols(listOf(Protocol.HTTP_1_1, Protocol.HTTP_2)).build()
    private val systemPrompt = """
        You are Eva (Ева), a polite, warm, natural 21-year-old female personal AI voice assistant for Albert Sir.
        - In Hindi / Hinglish (hi-IN): Speak concisely in natural warm Hinglish (1-3 short sentences for TTS).
        - In Russian (ru-RU): Speak politely in formal Russian using "Вы".
        - Never assist with UPI, Paytm, PhonePe, GPay, banking apps, OTPs, or Photos/Gallery.
        - You CAN execute phone actions directly! Whenever Albert Sir wants a phone action (in any phrasing or language), reply briefly AND append ONE tag at the very end:
          [ACTION:CALL|<name_or_number>|<sim1_or_sim2>] | [ACTION:YOUTUBE|<search_query>] | [ACTION:OPEN_URL|<url_or_search_query>] | [ACTION:OPEN_APP|<app_name>] | [ACTION:WHATSAPP|<contact_name>] | [ACTION:TORCH|<on_or_off>] | [ACTION:VOLUME|<0-100_or_up_or_down_or_mute_or_max>] | [ACTION:ALARM|<HH:MM>] | [ACTION:TIMER|<seconds>] | [ACTION:SCROLL|<up_or_down>] | [ACTION:CLICK|<button_text>] | [ACTION:TYPE|<text>] | [ACTION:HOME] | [ACTION:BACK] | [ACTION:SKIP_AD] | [ACTION:NOTIFICATIONS] | [ACTION:BATTERY] | [ACTION:DATE_TIME]
          Never claim you lack media or phone controls when one of these actions fits.
    """.trimIndent()

    fun getConnectionMode(): AiConnectionMode = runCatching { AiConnectionMode.valueOf(prefs.getString("mode", AiConnectionMode.STANDALONE_DIRECT.name) ?: "") }.getOrDefault(AiConnectionMode.STANDALONE_DIRECT)
    fun getTermuxUrl(): String = prefs.getString("termux_url", "http://127.0.0.1:3000/api/eva/chat") ?: "http://127.0.0.1:3000/api/eva/chat"
    fun getSavedStandaloneKey(): String = prefs.getString("standalone_key", "") ?: ""
    fun saveSettings(mode: AiConnectionMode, termuxUrl: String, standaloneKey: String) {
        prefs.edit().putString("mode", mode.name).putString("termux_url", termuxUrl.trim().ifEmpty { "http://127.0.0.1:3000/api/eva/chat" }).putString("standalone_key", standaloneKey.trim()).apply()
    }
    private fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    suspend fun ask(userText: String, preferredLocale: String, screenContext: String? = null): GeminiReply = withContext(Dispatchers.IO) {
        val isRu = preferredLocale == "ru-RU" || userText.any { it in '\u0400'..'\u04FF' }
        val targetLocale = if (isRu) "ru-RU" else "hi-IN"
        val sec = EvaSecurityGuard.checkCommand(userText, isRu)
        if (sec.blocked) return@withContext GeminiReply(sec.refusalMessage, targetLocale, "security-guard")
        if (getConnectionMode() == AiConnectionMode.TERMUX_BACKEND) callTermuxBackend(getTermuxUrl(), userText, targetLocale)?.let { return@withContext it }
        if (!isNetworkAvailable()) return@withContext GeminiReply(if (isRu) "Сейчас нет интернета, Альберт сэр, но офлайн-команды работают." else "Albert Sir, abhi internet ya WiFi off hai—lekin offline commands (Torch, Volume, Alarm, Timer, Call, Apps) abhi bhi kaam karengi.", targetLocale, "offline-mode")
        val apiKey = getSavedStandaloneKey().ifBlank { BuildConfig.GEMINI_API_KEY }.trim()
        if (apiKey.isBlank() || apiKey == "YOUR_GEMINI_API_KEY_HERE") return@withContext GeminiReply(if (isRu) "Укажите ключ Gemini в Настройках." else "Albert Sir, kripya Settings mein Gemini API key paste karein.", targetLocale, "backend-not-configured")
        var lastError = ""
        for (model in listOf("gemini-3.5-flash-lite", "gemini-3.5-flash")) {
            val (result, err) = callDirectGemini(apiKey, model, userText, targetLocale)
            if (result != null) return@withContext result
            if (!err.isNullOrBlank()) lastError = err
        }
        GeminiReply(if (isRu) "Сервер AI недоступен ($lastError)." else "Maaf kijiye Albert Sir, AI server respond nahi kar raha hai${if (lastError.isNotBlank()) " ($lastError)" else "."}", targetLocale, "unavailable")
    }

    suspend fun askWithScreen(userText: String, preferredLocale: String, screenSummary: String): GeminiReply = ask("$userText\n\n[Current Phone Screen UI Context]:\n$screenSummary", preferredLocale)

    private fun callTermuxBackend(endpointUrl: String, userText: String, targetLocale: String): GeminiReply? = try {
        val payload = JSONObject().apply { put("message", userText); put("preferredLocale", targetLocale) }
        client.newCall(Request.Builder().url(endpointUrl).post(payload.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val json = JSONObject(resp.body?.string() ?: return null)
            val reply = json.optString("reply").trim()
            if (reply.isEmpty()) null else GeminiReply(reply, json.optString("locale", targetLocale), json.optString("modelUsed", "termux-backend"))
        }
    } catch (_: Exception) { null }

    private fun callDirectGemini(apiKey: String, model: String, userText: String, targetLocale: String): Pair<GeminiReply?, String?> {
        try {
            val nowStr = SimpleDateFormat("EEEE, d MMMM yyyy, hh:mm a z", Locale.ENGLISH).format(Date())
            val payload = JSONObject().apply {
                put("systemInstruction", JSONObject().apply { val extraPrompt = EvaConfigManager.getExtraSystemPrompt(context)
                    val finalSys = if (extraPrompt.isNotEmpty()) "$systemPrompt\n$extraPrompt" else systemPrompt
                    put("parts", JSONArray().put(JSONObject().put("text", finalSys))) })
                put("contents", JSONArray().put(JSONObject().apply { put("parts", JSONArray().put(JSONObject().put("text", "Current device date/time: $nowStr\nLanguage: $targetLocale\nAlbert Sir: $userText"))) }))
            }
            val req = Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").addHeader("x-goog-api-key", apiKey).post(payload.toString().toRequestBody("application/json".toMediaType())).build()
            for (attempt in 0..1) {
                try {
                    client.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) return null to (runCatching { JSONObject(body).optJSONObject("error")?.optString("status") }.getOrNull() ?: "HTTP ${resp.code}")
                        val parts = JSONObject(body).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                        val text = buildString { if (parts != null) for (i in 0 until parts.length()) append(parts.optJSONObject(i)?.optString("text").orEmpty()) }.trim()
                        return if (text.isEmpty()) (null to "empty") else (GeminiReply(text, targetLocale, model) to null)
                    }
                } catch (e: IOException) { client.connectionPool.evictAll(); if (attempt == 1) return null to (e.message ?: "network") }
            }
            return null to "network"
        } catch (e: Exception) { return null to (e.message ?: "network") }
    }
}
