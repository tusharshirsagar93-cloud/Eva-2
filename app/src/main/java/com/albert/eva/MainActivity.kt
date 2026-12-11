package com.albert.eva

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.albert.eva.ai.AiConnectionMode
import com.albert.eva.ai.EvaGeminiClient
import com.albert.eva.audio.EvaAudioRouter
import com.albert.eva.rules.EvaLocalRules
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.albert.eva.security.EvaSecurityGuard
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
    private val permissionRefreshTick = mutableIntStateOf(0)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionRefreshTick.intValue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestCorePermissions()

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
                val finalReply = localRules.executeAiAction(aiReply.text, aiReply.locale)
                messagesState.add(ChatBubble("Eva", finalReply, aiReply.modelUsed))
                audioRouter.speak(finalReply, aiReply.locale)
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
                var showPermissionsDialog by remember { mutableStateOf(false) }
                var showAppAccessDialog by remember { mutableStateOf(false) }
                val refreshTick by permissionRefreshTick

                Scaffold(
                    topBar = {
                        @OptIn(ExperimentalMaterial3Api::class)
                        TopAppBar(
                            title = { Text("Eva Assistant", fontWeight = FontWeight.Bold) },
                            actions = {
                                TextButton(onClick = { showAppAccessDialog = true }) {
                                    Text("Apps")
                                }
                                TextButton(onClick = { showPermissionsDialog = true }) {
                                    Text("Permissions")
                                }
                                TextButton(onClick = { showBackendSettings = true }) {
                                    Text("Settings")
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

                if (showPermissionsDialog) {
                    key(refreshTick) {
                        PermissionsCenterDialog(
                            micGranted = hasPermission(Manifest.permission.RECORD_AUDIO),
                            callsAndContactsGranted = hasPermission(Manifest.permission.READ_CONTACTS) &&
                                hasPermission(Manifest.permission.CALL_PHONE),
                            calendarGranted = hasPermission(Manifest.permission.READ_CALENDAR) &&
                                hasPermission(Manifest.permission.WRITE_CALENDAR),
                            notificationsPostGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                hasPermission(Manifest.permission.POST_NOTIFICATIONS)
                            } else true,
                            accessibilityEnabled = EvaAccessibilityService.instance != null,
                            overlayEnabled = Settings.canDrawOverlays(this) && EvaFloatingService.isRunning,
                            overlayPermitted = Settings.canDrawOverlays(this),
                            notificationReaderEnabled = EvaNotificationService.instance != null,
                            batteryUnrestricted = isIgnoringBatteryOptimizations(),
                            onRequestRuntimeOrOpenAppSettings = { permGranted ->
                                if (!permGranted) {
                                    requestCorePermissions()
                                } else {
                                    openAppDetailsSettings()
                                }
                            },
                            onOpenAppDetails = { openAppDetailsSettings() },
                            onToggleAccessibility = {
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            onToggleOverlay = {
                                if (!Settings.canDrawOverlays(this)) {
                                    startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:$packageName")
                                        )
                                    )
                                } else {
                                    if (EvaFloatingService.isRunning) {
                                        EvaFloatingService.stop(this)
                                    } else {
                                        EvaFloatingService.start(this)
                                    }
                                    permissionRefreshTick.intValue++
                                }
                            },
                            onToggleNotificationReader = {
                                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            },
                            onOpenDefaultAssistant = {
                                startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                            },
                            onOpenBatterySettings = {
                                runCatching {
                                    if (!isIgnoringBatteryOptimizations()) {
                                        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                                    } else {
                                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                    }
                                }.onFailure {
                                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                }
                            },
                            onDismiss = { showPermissionsDialog = false }
                        )
                    }
                }

                if (showAppAccessDialog) {
                    AppAccessDialog(
                        context = this,
                        onDismiss = { showAppAccessDialog = false }
                    )
                }

                if (showBackendSettings) {
                    BackendSettingsDialog(
                        initialMode = geminiClient.getConnectionMode(),
                        initialUrl = geminiClient.getTermuxUrl(),
                        initialKey = geminiClient.getSavedStandaloneKey(),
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
        permissionRefreshTick.intValue++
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
private fun PermissionsCenterDialog(
    micGranted: Boolean,
    callsAndContactsGranted: Boolean,
    calendarGranted: Boolean,
    notificationsPostGranted: Boolean,
    accessibilityEnabled: Boolean,
    overlayEnabled: Boolean,
    overlayPermitted: Boolean,
    notificationReaderEnabled: Boolean,
    batteryUnrestricted: Boolean,
    onRequestRuntimeOrOpenAppSettings: (Boolean) -> Unit,
    onOpenAppDetails: () -> Unit,
    onToggleAccessibility: () -> Unit,
    onToggleOverlay: () -> Unit,
    onToggleNotificationReader: () -> Unit,
    onOpenDefaultAssistant: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Eva Permissions", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PermissionSwitchRow(
                    title = "Microphone",
                    subtitle = "Voice commands sunne ke liye",
                    checked = micGranted,
                    onToggle = { onRequestRuntimeOrOpenAppSettings(micGranted) }
                )
                PermissionSwitchRow(
                    title = "Phone & Contacts",
                    subtitle = "Contacts ko call lagane ke liye",
                    checked = callsAndContactsGranted,
                    onToggle = { onRequestRuntimeOrOpenAppSettings(callsAndContactsGranted) }
                )
                PermissionSwitchRow(
                    title = "Calendar & Reminders",
                    subtitle = "Meetings aur reminders add karne ke liye",
                    checked = calendarGranted,
                    onToggle = { onRequestRuntimeOrOpenAppSettings(calendarGranted) }
                )
                PermissionSwitchRow(
                    title = "App Notifications",
                    subtitle = "Foreground orb notification ke liye",
                    checked = notificationsPostGranted,
                    onToggle = { onRequestRuntimeOrOpenAppSettings(notificationsPostGranted) }
                )
                HorizontalDivider()
                PermissionSwitchRow(
                    title = "Phone Control (Accessibility)",
                    subtitle = "Screen read, click, scroll, Skip Ad",
                    checked = accessibilityEnabled,
                    onToggle = { onToggleAccessibility() }
                )
                PermissionSwitchRow(
                    title = "Floating Eva Orb (Overlay)",
                    subtitle = if (overlayPermitted) "Kisi bhi app ke upar Eva button" else "Overlay permission allow karein",
                    checked = overlayEnabled,
                    onToggle = { onToggleOverlay() }
                )
                PermissionSwitchRow(
                    title = "Notification Reader",
                    subtitle = "\"What did I miss\" & WhatsApp reply",
                    checked = notificationReaderEnabled,
                    onToggle = { onToggleNotificationReader() }
                )
                PermissionSwitchRow(
                    title = "Unrestricted Battery",
                    subtitle = "Background me Eva band na ho",
                    checked = batteryUnrestricted,
                    onToggle = { onOpenBatterySettings() }
                )
                OutlinedButton(
                    onClick = onOpenDefaultAssistant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Set Eva as Default Assistant")
                }
                TextButton(
                    onClick = onOpenAppDetails,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open Full App Permissions")
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}

@Composable
private fun PermissionSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onToggle
        )
    }
}

@Composable
private fun BackendSettingsDialog(
    initialMode: AiConnectionMode,
    initialUrl: String,
    initialKey: String,
    onDismiss: () -> Unit,
    onSave: (AiConnectionMode, String, String) -> Unit
) {
    var mode by remember { mutableStateOf(initialMode) }
    var termuxUrl by remember { mutableStateOf(initialUrl) }
    var standaloneKey by remember { mutableStateOf(initialKey) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AI Backend Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Standalone mode me bina Termux ke direct Gemini chalta hai.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == AiConnectionMode.STANDALONE_DIRECT,
                        onClick = { mode = AiConnectionMode.STANDALONE_DIRECT },
                        label = { Text("Standalone") }
                    )
                    FilterChip(
                        selected = mode == AiConnectionMode.TERMUX_BACKEND,
                        onClick = { mode = AiConnectionMode.TERMUX_BACKEND },
                        label = { Text("Termux (.env)") }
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

private data class AppTileInfo(
    val label: String,
    val icon: String,
    val bgHex: Long,
    val pkgHint: String
)

@Composable
private fun AppAccessDialog(
    context: Context,
    onDismiss: () -> Unit
) {
    val permittedTiles = remember {
        listOf(
            AppTileInfo("Phone", "📞", 0xFF0F9D58, "com.android.dialer"),
            AppTileInfo("WhatsApp", "💬", 0xFF25D366, "com.whatsapp"),
            AppTileInfo("YouTube", "▶", 0xFFFF0000, "com.google.android.youtube"),
            AppTileInfo("Music", "🎵", 0xFF1E293B, "music"),
            AppTileInfo("Chrome", "🌐", 0xFF2563EB, "com.android.chrome"),
            AppTileInfo("Maps", "📍", 0xFF0284C7, "com.google.android.apps.maps"),
            AppTileInfo("Camera", "📷", 0xFF1E293B, "camera"),
            AppTileInfo("Calc", "🧮", 0xFFEA580C, "calculator"),
            AppTileInfo("Schedule", "📅", 0xFF6D28D9, "calendar"),
            AppTileInfo("Settings", "⚙", 0xFF475569, "com.android.settings")
        )
    }

    val installedApps = remember {
        runCatching {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, 0)
                .mapNotNull { ri ->
                    val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                    val label = ri.loadLabel(pm).toString().trim()
                    if (label.isEmpty()) return@mapNotNull null
                    Triple(label, pkg, pkg in EvaSecurityGuard.BLOCKED_PACKAGES)
                }
                .distinctBy { it.second }
                .sortedWith(compareBy<Triple<String, String, Boolean>> { !it.third }.thenBy { it.first.lowercase() })
        }.getOrDefault(emptyList())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("App Access & Privacy Shield", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "Permitted Apps",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold
                )

                permittedTiles.chunked(4).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowItems.forEach { item ->
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(item.bgHex)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(item.icon, color = Color.White, style = MaterialTheme.typography.titleMedium)
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    item.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                        repeat(4 - rowItems.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }

                HorizontalDivider()

                Text(
                    "Hard-Blocked Apps (Privacy Lock)",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color(0xFFB91C1C),
                    fontWeight = FontWeight.SemiBold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("GPay / UPI", "SBI / HDFC", "Photos / Gallery").forEach { lockedLabel ->
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFFEF2F2))
                                .border(1.dp, Color(0xFFFECACA), RoundedCornerShape(12.dp))
                                .padding(vertical = 10.dp, horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("🔒", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                lockedLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFB91C1C),
                                textAlign = TextAlign.Center,
                                maxLines = 2
                            )
                        }
                    }
                }

                if (installedApps.isNotEmpty()) {
                    HorizontalDivider()
                    val allowedCount = installedApps.count { !it.third }
                    val blockedCount = installedApps.count { it.third }
                    Text(
                        "Phone Apps ($allowedCount Allowed · $blockedCount Locked)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    installedApps.forEach { (appName, _, isBlocked) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isBlocked) Color(0xFFFEF2F2) else Color(0xFFF0FDF4))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                appName,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (isBlocked) "🔒 Blocked" else "✓ Allowed",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isBlocked) Color(0xFFB91C1C) else Color(0xFF15803D),
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Done")
            }
        }
    )
}
