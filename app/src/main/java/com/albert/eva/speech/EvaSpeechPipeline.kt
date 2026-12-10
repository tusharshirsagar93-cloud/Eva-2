package com.albert.eva.speech

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

class EvaSpeechPipeline(
    private val context: Context,
    private val onInterimResult: (String) -> Unit,
    private val onFinalCommand: (String) -> Unit,
    private val onListeningStateChanged: (Boolean) -> Unit,
    private val onErrorMessage: (String) -> Unit
) {
    var wakeWordOnly: Boolean = false
    var currentLocale: String = "hi-IN"

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var isActive = false
    private var isPausedForTts = false
    private var isMutedForRestart = false
    private var busyErrorStreak = 0
    private val restartRunnable = Runnable { if (isActive && !isPausedForTts) beginSession() }

    private val wakeVariants = listOf(
        "hello eva", "hey eva", "ok eva", "eva", "привет ева", "ева",
        "हेलो एवा", "हेलो एवं", "हेलो युवा", "हेल्लो एवा", "हेल्लो इवा", "एवा", "एवं"
    )

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onErrorMessage("SpeechRecognizer unavailable on this device.")
            return
        }
        isActive = true; isPausedForTts = false; busyErrorStreak = 0
        onListeningStateChanged(true)
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.post { beginSession() }
    }

    fun stop() {
        isActive = false; isPausedForTts = false
        mainHandler.removeCallbacks(restartRunnable)
        onListeningStateChanged(false)
        restoreChimeStreams()
        mainHandler.post {
            try { speechRecognizer?.cancel(); speechRecognizer?.destroy() } catch (_: Exception) {}
            speechRecognizer = null
        }
    }

    fun pauseForTts() {
        isPausedForTts = true
        mainHandler.removeCallbacks(restartRunnable)
        restoreChimeStreams()
        mainHandler.post {
            try { speechRecognizer?.cancel(); speechRecognizer?.destroy() } catch (_: Exception) {}
            speechRecognizer = null
        }
    }

    fun resumeAfterTts() {
        if (!isPausedForTts) return
        isPausedForTts = false
        if (isActive) {
            mainHandler.removeCallbacks(restartRunnable)
            mainHandler.postDelayed(restartRunnable, 450L)
        }
    }

    private fun muteChimeStreams(mute: Boolean) {
        try {
            val d = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
            if (mute && !isMutedForRestart) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, d, 0)
                audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, d, 0)
                isMutedForRestart = true
            } else if (!mute && isMutedForRestart) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, d, 0)
                audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, d, 0)
                isMutedForRestart = false
            }
        } catch (_: SecurityException) {}
    }

    private fun restoreChimeStreams() = muteChimeStreams(false)

    private fun scheduleRestart(delayMs: Long) {
        if (!isActive || isPausedForTts) return
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.postDelayed(restartRunnable, delayMs)
    }

    private fun beginSession() {
        if (!isActive || isPausedForTts) return
        if (audioManager.mode == AudioManager.MODE_IN_CALL) {
            stop(); onErrorMessage("Phone call active — mic paused."); return
        }
        try { speechRecognizer?.cancel(); speechRecognizer?.destroy() } catch (_: Exception) {}
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { restoreChimeStreams(); busyErrorStreak = 0 }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    restoreChimeStreams()
                    if (!isActive || isPausedForTts) return
                    if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_AUDIO) {
                        busyErrorStreak++
                        if (busyErrorStreak >= 3) {
                            stop(); onErrorMessage("Mic busy — Start Mic tap karein."); return
                        }
                        scheduleRestart(1500L)
                    } else {
                        busyErrorStreak = 0; scheduleRestart(350L)
                    }
                }
                override fun onResults(results: Bundle?) {
                    busyErrorStreak = 0
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    if (spoken.isNotEmpty() && !isPausedForTts) handleTranscript(spoken)
                    scheduleRestart(300L)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotEmpty() && !isPausedForTts) onInterimResult(partial)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        muteChimeStreams(true)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLocale)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        speechRecognizer?.startListening(intent)
        mainHandler.postDelayed({ restoreChimeStreams() }, 500L)
    }

    private fun handleTranscript(spoken: String) {
        val lower = spoken.lowercase().trim()
        for (variant in wakeVariants) {
            if (lower == variant || lower.startsWith("$variant ") || lower.startsWith("$variant,")) {
                val stripped = spoken.drop(variant.length).trimStart(' ', ',', ':', '-')
                onFinalCommand(if (stripped.isNotEmpty()) stripped else spoken)
                return
            }
        }
        if (!wakeWordOnly) onFinalCommand(spoken)
    }
}
