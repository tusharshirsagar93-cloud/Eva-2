package com.albert.eva.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.albert.eva.MainActivity
import com.albert.eva.ai.EvaGeminiClient
import com.albert.eva.audio.EvaAudioRouter
import com.albert.eva.rules.EvaLocalRules
import com.albert.eva.speech.EvaSpeechPipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

class EvaFloatingService : Service() {

    companion object {
        private const val CHANNEL_ID = "eva_floating_channel"
        private const val NOTIF_ID = 2001

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, EvaFloatingService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, EvaFloatingService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private var floatingView: TextView? = null

    private lateinit var audioRouter: EvaAudioRouter
    private lateinit var localRules: EvaLocalRules
    private lateinit var geminiClient: EvaGeminiClient
    private lateinit var speechPipeline: EvaSpeechPipeline
    private var isListening = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        startForegroundNotification()

        localRules = EvaLocalRules(this)
        geminiClient = EvaGeminiClient(this)
        audioRouter = EvaAudioRouter(this) { }
        audioRouter.onSpeakingStateChanged = { speaking ->
            if (speaking) speechPipeline.pauseForTts() else speechPipeline.resumeAfterTts()
        }

        speechPipeline = EvaSpeechPipeline(
            context = this,
            onInterimResult = { },
            onFinalCommand = { cmd -> handleCommand(cmd) },
            onListeningStateChanged = { active ->
                isListening = active
                updateOrbAppearance(active)
            },
            onErrorMessage = { }
        )

        attachFloatingOrb()
    }

    private fun handleCommand(command: String) {
        speechPipeline.stop()
        val local = localRules.evaluateAndExecute(command, "auto")
        if (local != null) {
            audioRouter.speak(local.reply, local.locale)
            return
        }

        scope.launch {
            val screenSummary = EvaAccessibilityService.instance?.dumpScreenSummary()
            val reply = if (!screenSummary.isNullOrBlank() && screenSummary != "BLOCKED_SENSITIVE_APP") {
                geminiClient.askWithScreen(command, "auto", screenSummary)
            } else {
                geminiClient.ask(command, "auto")
            }
            val finalReply = localRules.executeAiAction(reply.text, reply.locale)
            audioRouter.speak(finalReply, reply.locale)
        }
    }

    private fun attachFloatingOrb() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val sizePx = (58 * density).toInt()

        val orb = TextView(this).apply {
            text = "EVA"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#6C47FF"))
                setStroke((2 * density).toInt(), Color.parseColor("#D8CCFF"))
            }
            elevation = 12f
        }

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (24 * density).toInt()
            y = (260 * density).toInt()
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        orb.setOnTouchListener(View.OnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    runCatching { windowManager.updateViewLayout(orb, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.rawX - initialTouchX) > 12 || abs(event.rawY - initialTouchY) > 12
                    if (!moved) {
                        if (isListening) {
                            speechPipeline.stop()
                        } else {
                            speechPipeline.start()
                        }
                    }
                    true
                }
                else -> false
            }
        })

        floatingView = orb
        windowManager.addView(orb, params)
    }

    private fun updateOrbAppearance(listening: Boolean) {
        val orb = floatingView ?: return
        val density = resources.displayMetrics.density
        orb.post {
            orb.text = if (listening) "●" else "EVA"
            orb.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (listening) "#E53935" else "#6C47FF"))
                setStroke((2 * density).toInt(), Color.parseColor("#FFFFFF"))
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Eva Floating Assistant",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
    }

    private fun startForegroundNotification() {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Eva is active")
            .setContentText("Tap the floating EVA orb over any app to speak")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
        startForeground(NOTIF_ID, notif)
    }

    override fun onDestroy() {
        isRunning = false
        speechPipeline.stop()
        audioRouter.shutdown()
        floatingView?.let { runCatching { windowManager.removeView(it) } }
        floatingView = null
        scope.cancel()
        super.onDestroy()
    }
}
