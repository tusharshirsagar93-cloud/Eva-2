package com.albert.eva

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.albert.eva.ai.AiConnectionMode
import com.albert.eva.ai.EvaGeminiClient
import com.albert.eva.audio.EvaAudioRouter
import com.albert.eva.config.EvaConfigManager
import com.albert.eva.rules.EvaLocalRules
import com.albert.eva.security.EvaSecurityGuard
import com.albert.eva.service.EvaAccessibilityService
import com.albert.eva.service.EvaFloatingService
import com.albert.eva.service.EvaNotificationService
import com.albert.eva.speech.EvaSpeechPipeline
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class ChatBubble(
    val sender: String,
    val text: String,
    val meta: String
)

class MainActivity : ComponentActivity() {

    private lateinit var audioRouter: EvaAudioRouter
    private lateinit var localRules: EvaLocalRules
    private lateinit var speechPipeline: EvaSpeechPipeline
    private lateinit var geminiClient: EvaGeminiClient
    private lateinit var webView: WebView

    private var resumeMicOnForeground = false
    private var isListening = false
    private var wakeWordOnly = false
    private var selectedLocale = "auto"
    private var syncStatusText = "Hybrid Mode · Ready"

    private val messages = mutableListOf(
        ChatBubble(
            sender = "Eva",
            text = "Namaste Albert Sir! Main Eva hoon. Hybrid Mode active hai — aap Hindi, Hinglish, English ya Russian mein bol sakte hain.",
            meta = "Local Greeting · TTS Ready"
        )
    )

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        notifyPermissionsToJs()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestCorePermissions()

        localRules = EvaLocalRules(this)
        geminiClient = EvaGeminiClient(this)
        audioRouter = EvaAudioRouter(this) { }
        audioRouter.onSpeakingStateChanged = { speaking ->
            if (speaking) speechPipeline.pauseForTts() else speechPipeline.resumeAfterTts()
        }

        speechPipeline = EvaSpeechPipeline(
            context = this,
            onInterimResult = { interim ->
                evalJs("window.onEvaInterim && window.onEvaInterim(${JSONObject.quote(interim)});")
            },
            onFinalCommand = { cmd ->
                evalJs("window.onEvaInterim && window.onEvaInterim('');")
                processCommand(cmd)
            },
            onListeningStateChanged = { active ->
                isListening = active
                evalJs("window.onEvaListeningChanged && window.onEvaListeningChanged($active);")
            },
            onErrorMessage = { err ->
                appendMessage("Eva", err, "Speech Error")
            }
        )

        if (intent?.action == Intent.ACTION_ASSIST) {
            resumeMicOnForeground = true
        }

        val container = FrameLayout(this)
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            webChromeClient = WebChromeClient()
            webViewClient = WebViewClient()
            addJavascriptInterface(EvaBridge(), "EvaBridge")
        }
        container.addView(
            webView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        ViewCompat.setOnApplyWindowInsetsListener(container) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(container)
        webView.loadUrl(EvaConfigManager.getUiUrl(this))

        runLiveSync(reloadOnUpdate = true)
    }

    private fun runLiveSync(reloadOnUpdate: Boolean) {
        lifecycleScope.launch {
            val (ok, msg) = EvaConfigManager.syncFromGitHub(this@MainActivity)
            syncStatusText = msg
            evalJs("window.onSyncStatus && window.onSyncStatus(${JSONObject.quote(msg)});")
            if (ok && reloadOnUpdate && msg.contains("Updated")) {
                webView.loadUrl(EvaConfigManager.getUiUrl(this@MainActivity))
            }
        }
    }

    private fun evalJs(script: String) {
        if (!::webView.isInitialized) return
        runOnUiThread {
            webView.evaluateJavascript(script, null)
        }
    }

    private fun appendMessage(sender: String, text: String, meta: String) {
        messages.add(ChatBubble(sender, text, meta))
        evalJs("window.onEvaMessage && window.onEvaMessage(${JSONObject.quote(sender)}, ${JSONObject.quote(text)}, ${JSONObject.quote(meta)});")
    }

    private fun processCommand(command: String) {
        appendMessage("Albert Sir", command, "Voice / Text")

        val local = localRules.evaluateAndExecute(command, selectedLocale)
        if (local != null) {
            appendMessage("Eva", local.reply, "${local.actionLabel} · Instant")
            audioRouter.speak(local.reply, local.locale)
            return
        }

        lifecycleScope.launch {
            val lower = command.lowercase()
            val wantsScreen = Regex("(screen|dikh\\s*raha|dikha|likha|website|page|summarize|kya\\s*hai)").containsMatchIn(lower)
            val screenSummary = if (wantsScreen) EvaAccessibilityService.instance?.dumpScreenSummary() else null
            val aiReply = if (!screenSummary.isNullOrBlank() && screenSummary != "BLOCKED_SENSITIVE_APP") {
                geminiClient.askWithScreen(command, selectedLocale, screenSummary)
            } else {
                geminiClient.ask(command, selectedLocale)
            }
            val finalReply = localRules.executeAiAction(aiReply.text, aiReply.locale)
            appendMessage("Eva", finalReply, aiReply.modelUsed)
            audioRouter.speak(finalReply, aiReply.locale)
        }
    }

    private fun notifyPermissionsToJs() {
        evalJs("window.onPermissionsUpdated && window.onPermissionsUpdated();")
    }

    private fun requestCorePermissions() {
        val permissions = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun openAppDetailsSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_ASSIST) {
            resumeMicOnForeground = true
        }
    }

    override fun onResume() {
        super.onResume()
        notifyPermissionsToJs()
        if (::speechPipeline.isInitialized && resumeMicOnForeground && !speechPipeline.isListening()) {
            speechPipeline.start()
        }
    }

    override fun onStop() {
        super.onStop()
        if (::speechPipeline.isInitialized) {
            if (speechPipeline.isListening()) resumeMicOnForeground = true
            speechPipeline.stop()
        }
    }

    override fun onDestroy() {
        speechPipeline.stop()
        audioRouter.shutdown()
        super.onDestroy()
    }

    inner class EvaBridge {
        @JavascriptInterface
        fun sendCommand(text: String) {
            val clean = text.trim()
            if (clean.isEmpty()) return
            runOnUiThread { processCommand(clean) }
        }

        @JavascriptInterface
        fun toggleMic() {
            runOnUiThread {
                if (speechPipeline.isListening()) {
                    resumeMicOnForeground = false
                    speechPipeline.stop()
                } else {
                    resumeMicOnForeground = true
                    speechPipeline.start()
                }
            }
        }

        @JavascriptInterface
        fun setWakeWordOnly(enabled: Boolean) {
            runOnUiThread {
                wakeWordOnly = enabled
                speechPipeline.wakeWordOnly = enabled
            }
        }

        @JavascriptInterface
        fun setLocale(code: String) {
            runOnUiThread {
                selectedLocale = code
                speechPipeline.currentLocale = when (code) {
                    "ru-RU" -> "ru-RU"
                    "en-IN" -> "en-IN"
                    else -> "hi-IN"
                }
            }
        }

        @JavascriptInterface
        fun getInitialStateJson(): String {
            val arr = JSONArray()
            messages.forEach { m ->
                arr.put(JSONObject().apply {
                    put("sender", m.sender)
                    put("text", m.text)
                    put("meta", m.meta)
                })
            }
            return JSONObject().apply {
                put("messages", arr)
                put("listening", isListening)
                put("wakeWordOnly", wakeWordOnly)
                put("locale", selectedLocale)
                put("syncStatus", syncStatusText)
            }.toString()
        }

        @JavascriptInterface
        fun getPermissionsJson(): String {
            val notifPost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                hasPermission(Manifest.permission.POST_NOTIFICATIONS)
            } else true
            return JSONObject().apply {
                put("mic", hasPermission(Manifest.permission.RECORD_AUDIO))
                put("calls", hasPermission(Manifest.permission.READ_CONTACTS) && hasPermission(Manifest.permission.CALL_PHONE))
                put("calendar", hasPermission(Manifest.permission.READ_CALENDAR) && hasPermission(Manifest.permission.WRITE_CALENDAR))
                put("notifPost", notifPost)
                put("accessibility", EvaAccessibilityService.instance != null)
                put("overlayPermitted", Settings.canDrawOverlays(this@MainActivity))
                put("overlay", Settings.canDrawOverlays(this@MainActivity) && EvaFloatingService.isRunning)
                put("notifReader", EvaNotificationService.instance != null)
                put("battery", isIgnoringBatteryOptimizations())
            }.toString()
        }

        @JavascriptInterface
        fun togglePermission(key: String) {
            runOnUiThread {
                when (key) {
                    "mic" -> if (!hasPermission(Manifest.permission.RECORD_AUDIO)) requestCorePermissions() else openAppDetailsSettings()
                    "calls" -> if (!(hasPermission(Manifest.permission.READ_CONTACTS) && hasPermission(Manifest.permission.CALL_PHONE))) requestCorePermissions() else openAppDetailsSettings()
                    "calendar" -> if (!(hasPermission(Manifest.permission.READ_CALENDAR) && hasPermission(Manifest.permission.WRITE_CALENDAR))) requestCorePermissions() else openAppDetailsSettings()
                    "notif_post" -> {
                        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) hasPermission(Manifest.permission.POST_NOTIFICATIONS) else true
                        if (!granted) requestCorePermissions() else openAppDetailsSettings()
                    }
                    "accessibility" -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    "overlay" -> {
                        if (!Settings.canDrawOverlays(this@MainActivity)) {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        } else {
                            if (EvaFloatingService.isRunning) EvaFloatingService.stop(this@MainActivity)
                            else EvaFloatingService.start(this@MainActivity)
                            notifyPermissionsToJs()
                        }
                    }
                    "notif_reader" -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    "battery" -> {
                        runCatching {
                            if (!isIgnoringBatteryOptimizations()) {
                                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                            } else {
                                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            }
                        }.onFailure {
                            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    }
                    "default_assistant" -> startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                    "app_details" -> openAppDetailsSettings()
                }
            }
        }

        @JavascriptInterface
        fun getInstalledAppsJson(): String {
            val extraBlocked = EvaConfigManager.getExtraBlockedPackages(this@MainActivity)
            val allBlocked = EvaSecurityGuard.BLOCKED_PACKAGES + extraBlocked
            val list = runCatching {
                val pm = packageManager
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, 0)
                    .mapNotNull { ri ->
                        val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                        val label = ri.loadLabel(pm).toString().trim()
                        if (label.isEmpty()) return@mapNotNull null
                        Triple(label, pkg, pkg in allBlocked)
                    }
                    .distinctBy { it.second }
                    .sortedWith(compareBy<Triple<String, String, Boolean>> { !it.third }.thenBy { it.first.lowercase() })
            }.getOrDefault(emptyList())

            val arr = JSONArray()
            var allowedCount = 0
            var blockedCount = 0
            list.forEach { (name, _, blocked) ->
                if (blocked) blockedCount++ else allowedCount++
                arr.put(JSONObject().apply {
                    put("name", name)
                    put("blocked", blocked)
                })
            }
            return JSONObject().apply {
                put("allowedCount", allowedCount)
                put("blockedCount", blockedCount)
                put("apps", arr)
            }.toString()
        }

        @JavascriptInterface
        fun getAiSettingsJson(): String {
            return JSONObject().apply {
                put("mode", geminiClient.getConnectionMode().name)
                put("termuxUrl", geminiClient.getTermuxUrl())
                put("standaloneKey", geminiClient.getSavedStandaloneKey())
            }.toString()
        }

        @JavascriptInterface
        fun saveAiSettings(mode: String, termuxUrl: String, standaloneKey: String) {
            runOnUiThread {
                val parsed = runCatching { AiConnectionMode.valueOf(mode) }
                    .getOrDefault(AiConnectionMode.STANDALONE_DIRECT)
                geminiClient.saveSettings(parsed, termuxUrl, standaloneKey)
            }
        }

        @JavascriptInterface
        fun syncNow() {
            runOnUiThread {
                evalJs("window.onSyncStatus && window.onSyncStatus('Syncing...');")
                runLiveSync(reloadOnUpdate = true)
            }
        }
    }
}
