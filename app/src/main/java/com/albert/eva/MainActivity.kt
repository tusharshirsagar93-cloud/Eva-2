package com.albert.eva

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.albert.eva.ai.AiConnectionMode
import com.albert.eva.ai.EvaGeminiClient
import com.albert.eva.audio.EvaAudioRouter
import com.albert.eva.rules.EvaLocalRules
import com.albert.eva.service.EvaAccessibilityService
import com.albert.eva.service.EvaFloatingService
import com.albert.eva.service.EvaNotificationService
import com.albert.eva.speech.EvaSpeechPipeline
import kotlinx.coroutines.launch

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
    private var resumeMicOnForeground = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Permissions handled gracefully at runtime */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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

        localRules = EvaLocalRules(this)
        geminiClient = EvaGeminiClient(this)
        audioRouter = EvaAudioRouter(this) { /* TTS initialized */ }
        audioRouter.onSpeakingStateChanged = { speaking ->
            if (speaking) speechPipeline.pauseForTts() else speechPipeline.resumeAfterTts()
        }

        val messagesState = mutableStateListOf(
            ChatBubble(
                sender = "Eva",
                text = "Namaste Albert Sir! Main Eva hoon. Direct Mode active hai — aap Hindi, Hinglish ya Russian mein bol sakte hain.",
                meta = "Local Greeting · TTS Ready"
            )
        )
        val isListeningState = mutableStateOf(false)
        val wakeWordOnlyState = mutableStateOf(false)
        val selectedLocaleState = mutableStateOf("auto")
        val interimState = mutableStateOf("")

        fun processCommand(command: String) {
            messagesState.add(ChatBubble("Albert Sir", command, "Voice / Text"))

            val local = localRules.evaluateAndExecute(command, selectedLocaleState.value)
            if (local != null) {
                messagesState.add(ChatBubble("Eva", local.reply, "${local.actionLabel} · Instant"))
                audioRouter.speak(local.reply, local.locale)
                return
            }

            lifecycleScope.launch {
                val lower = command.lowercase()
                val wantsScreen = Regex("(screen|dikh\\s*raha|dikha|likha|website|page|summarize|kya\\s*hai)").containsMatchIn(lower)
                val screenSummary = if (wantsScreen) EvaAccessibilityService.instance?.dumpScreenSummary() else null
                val aiReply = if (!screenSummary.isNullOrBlank() && screenSummary != "BLOCKED_SENSITIVE_APP") {
                    geminiClient.askWithScreen(command, selectedLocaleState.value, screenSummary)
                } else {
                    geminiClient.ask(command, selectedLocaleState.value)
                }
                messagesState.add(ChatBubble("Eva", aiReply.text, aiReply.modelUsed))
                audioRouter.speak(aiReply.text, aiReply.locale)
            }
        }

        speechPipeline = EvaSpeechPipeline(
            context = this,
            onInterimResult = { interimState.value = it },
            onFinalCommand = { cmd ->
                interimState.value = ""
                processCommand(cmd)
            },
            onListeningStateChanged = { active -> isListeningState.value = active },
            onErrorMessage = { err -> messagesState.add(ChatBubble("Eva", err, "Speech Error")) }
        )

        if (intent?.action == Intent.ACTION_ASSIST) {
            resumeMicOnForeground = true
        }

        setContent {
            MaterialTheme {
                var inputText by remember { mutableStateOf("") }
                var showBackendSettings by remember { mutableStateOf(false) }

                Scaffold(
                    topBar = {
                        @OptIn(ExperimentalMaterial3Api::class)
                        TopAppBar(
                            title = { Text("Eva Assistant", fontWeight = FontWeight.Bold) },
                            actions = {
                                TextButton(onClick = { showBackendSettings = true }) {
                                    Text("Settings")
                                }
                                TextButton(onClick = {
                                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                }) {
                                    Text("Phone Control")
                                }
                            }
                        )
                    }
                ) { padding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = !wakeWordOnlyState.value,
                                onClick = {
                                    wakeWordOnlyState.value = false
                                    speechPipeline.wakeWordOnly = false
                                },
                                label = { Text("Direct Mode") }
                            )
                            FilterChip(
                                selected = wakeWordOnlyState.value,
                                onClick = {
                                    wakeWordOnlyState.value = true
                                    speechPipeline.wakeWordOnly = true
                                },
                                label = { Text("Hello Eva") }
                            )
                            Spacer(Modifier.weight(1f))
                            Button(
                                onClick = {
                                    if (isListeningState.value) {
                                        resumeMicOnForeground = false
                                        speechPipeline.stop()
                                    } else {
                                        resumeMicOnForeground = true
                                        speechPipeline.start()
                                    }
                                }
                            ) {
                                Text(if (isListeningState.value) "Stop Mic" else "Start Mic")
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("auto" to "Auto", "hi-IN" to "Hinglish", "ru-RU" to "Русский").forEach { (code, label) ->
                                FilterChip(
                                    selected = selectedLocaleState.value == code,
                                    onClick = {
                                        selectedLocaleState.value = code
                                        speechPipeline.currentLocale = if (code == "ru-RU") "ru-RU" else "hi-IN"
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }

                        if (interimState.value.isNotEmpty()) {
                            Text(
                                text = "Hearing: ${interimState.value}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(messagesState) { item ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Text("${item.sender} · ${item.meta}", style = MaterialTheme.typography.labelSmall)
                                        Spacer(Modifier.height(4.dp))
                                        Text(item.text, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                modifier = Modifier.weight(1f),
                                placeholder = { Text("Hindi, Hinglish, or Russian...") },
                                singleLine = true
                            )
                            Button(onClick = {
                                if (inputText.isNotBlank()) {
                                    val cmd = inputText.trim()
                                    inputText = ""
                                    processCommand(cmd)
                                }
                            }) {
                                Text("Send")
                            }
                        }
                    }
                }

                if (showBackendSettings) {
                    BackendSettingsDialog(
                        initialMode = geminiClient.getConnectionMode(),
                        initialUrl = geminiClient.getTermuxUrl(),
                        initialKey = geminiClient.getSavedStandaloneKey(),
                        onToggleOverlay = {
                            if (!Settings.canDrawOverlays(this)) {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:$packageName")
                                )
                                startActivity(intent)
                            } else if (EvaFloatingService.isRunning) {
                                EvaFloatingService.stop(this)
                            } else {
                                EvaFloatingService.start(this)
                            }
                        },
                        onOpenNotifications = {
                            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        },
                        onOpenDefaultAssistant = {
                            startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                        },
                        onDismiss = { showBackendSettings = false },
                        onSave = { mode, url, key ->
                            geminiClient.saveSettings(mode, url, key)
                            showBackendSettings = false
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_ASSIST) {
            resumeMicOnForeground = true
        }
    }

    override fun onResume() {
        super.onResume()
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
}

@Composable
private fun BackendSettingsDialog(
    initialMode: AiConnectionMode,
    initialUrl: String,
    initialKey: String,
    onToggleOverlay: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenDefaultAssistant: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (AiConnectionMode, String, String) -> Unit
) {
    var mode by remember { mutableStateOf(initialMode) }
    var termuxUrl by remember { mutableStateOf(initialUrl) }
    var standaloneKey by remember { mutableStateOf(initialKey) }
    val overlayActive = EvaFloatingService.isRunning
    val notifActive = EvaNotificationService.instance != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Eva Settings & Permissions") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Option A keeps your key safe inside Termux .env. Option B lets standalone APKs call Gemini directly.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == AiConnectionMode.TERMUX_BACKEND,
                        onClick = { mode = AiConnectionMode.TERMUX_BACKEND },
                        label = { Text("Termux (.env)") }
                    )
                    FilterChip(
                        selected = mode == AiConnectionMode.STANDALONE_DIRECT,
                        onClick = { mode = AiConnectionMode.STANDALONE_DIRECT },
                        label = { Text("Standalone") }
                    )
                }
                if (mode == AiConnectionMode.TERMUX_BACKEND) {
                    OutlinedTextField(
                        value = termuxUrl,
                        onValueChange = { termuxUrl = it },
                        label = { Text("Termux Backend URL") },
                        singleLine = true
                    )
                } else {
                    OutlinedTextField(
                        value = standaloneKey,
                        onValueChange = { standaloneKey = it },
                        label = { Text("Gemini Key (saved locally)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                }
                HorizontalDivider()
                Text("Eva System Features", style = MaterialTheme.typography.labelMedium)
                OutlinedButton(
                    onClick = onToggleOverlay,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (overlayActive) "Stop Floating Eva Orb" else "Use Eva Over Any App (Overlay)")
                }
                OutlinedButton(
                    onClick = onOpenNotifications,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (notifActive) "Notification Reader: Active" else "Enable Notification Reader")
                }
                OutlinedButton(
                    onClick = onOpenDefaultAssistant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Set Eva as Default Assistant")
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(mode, termuxUrl, standaloneKey) }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
