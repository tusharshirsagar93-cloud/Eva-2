package com.albert.eva.config

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

object EvaConfigManager {

    private const val RAW_BASE = "https://raw.githubusercontent.com/tusharshirsagar93-cloud/Eva-2/main/app/src/main/assets"
    private const val CONFIG_FILE = "eva_config.json"
    private const val UI_FILE = "eva_ui.html"

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedConfig: JSONObject? = null

    private fun cacheDir(context: Context): File {
        return File(context.filesDir, "live_cache").apply { if (!exists()) mkdirs() }
    }

    fun getUiUrl(context: Context): String {
        val cachedUi = File(cacheDir(context), UI_FILE)
        return if (cachedUi.exists() && cachedUi.length() > 1000 &&
            runCatching { cachedUi.readText().contains("EvaBridge") }.getOrDefault(false)
        ) {
            cachedUi.toURI().toString()
        } else {
            "file:///android_asset/$UI_FILE"
        }
    }

    fun getConfig(context: Context): JSONObject {
        cachedConfig?.let { return it }
        val cached = File(cacheDir(context), CONFIG_FILE)
        val raw = if (cached.exists() && cached.length() > 10) {
            runCatching { cached.readText() }.getOrNull()
        } else null
        val jsonText = raw ?: runCatching {
            context.assets.open(CONFIG_FILE).bufferedReader().use { it.readText() }
        }.getOrDefault("{}")
        val obj = runCatching { JSONObject(jsonText) }.getOrDefault(JSONObject())
        cachedConfig = obj
        return obj
    }

    fun getExtraBlockedPackages(context: Context): Set<String> {
        val arr = getConfig(context).optJSONArray("extraBlockedPackages") ?: return emptySet()
        val set = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val pkg = arr.optString(i).trim()
            if (pkg.isNotEmpty()) set.add(pkg)
        }
        return set
    }

    fun getUrlShortcut(context: Context, query: String): String? {
        val shortcuts = getConfig(context).optJSONObject("urlShortcuts") ?: return null
        val q = query.lowercase().trim()
        val keys = shortcuts.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (q == key.lowercase() || q.contains(key.lowercase())) {
                val url = shortcuts.optString(key).trim()
                if (url.startsWith("http")) return url
            }
        }
        return null
    }

    fun getExtraSystemPrompt(context: Context): String {
        return getConfig(context).optString("extraSystemPrompt").trim()
    }

    suspend fun syncFromGitHub(context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        var updatedAny = false
        try {
            val cfgReq = Request.Builder().url("$RAW_BASE/$CONFIG_FILE?t=${System.currentTimeMillis()}").build()
            client.newCall(cfgReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val parsed = runCatching { JSONObject(body) }.getOrNull()
                    if (parsed != null) {
                        val target = File(cacheDir(context), CONFIG_FILE)
                        if (!target.exists() || target.readText() != body) {
                            target.writeText(body)
                            cachedConfig = parsed
                            updatedAny = true
                        }
                    }
                }
            }

            val uiReq = Request.Builder().url("$RAW_BASE/$UI_FILE?t=${System.currentTimeMillis()}").build()
            client.newCall(uiReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    if (body.length > 1000 && body.contains("EvaBridge")) {
                        val target = File(cacheDir(context), UI_FILE)
                        if (!target.exists() || target.readText() != body) {
                            target.writeText(body)
                            updatedAny = true
                        }
                    }
                }
            }
            true to if (updatedAny) "Live Sync: Updated" else "Live Sync: Up to date"
        } catch (_: Exception) {
            false to "Offline Mode"
        }
    }
}
