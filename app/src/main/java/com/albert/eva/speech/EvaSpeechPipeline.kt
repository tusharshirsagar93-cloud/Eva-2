package com.albert.eva.speech

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
    // Direct Mode ON by default (wakeWordOnly = false)
    var wakeWordOnly: Boolean = false
    var currentLocale: String = "hi-IN"

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var isActive = false
    private var isPausedForTts = false
    private var isMutedForRestart = false
    private var busyErrorStreak = 0
    private var noMatchStreak = 0
    private var forceOfflineStt = false

    companion object {
        @Volatile
        private var activePipeline: EvaSpeechPipeline? = null
    }

    private val wakeVariants = listOf(
        "hello eva", "hey eva", "ok eva", "eva",
        "привет ева", "ева",
        "हेलो एवा", "हैलो एवा", "हेलो एवं", "हेलो युवा", "हैलो युवा",
        "हेलो इवा", "हैलो इवा", "हेलो ईवा", "हैलो ईवा",
        "एवा", "एवं", "युवा", "इवा", "ईवा"
    )

    fun isListening(): Boolean = isActive

    private fun isOnline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun start() {
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onErrorMessage("SpeechRecognizer unavailable on this device.")
                return@post
            }
            val previous = activePipeline
            if (previous != null && previous !== this) {
                previous.stop()
            }
            activePipeline = this
            isActive = true
            isPausedForTts = false
            busyErrorStreak = 0
            noMatchStreak = 0
            onListeningStateChanged(true)
            beginSession(0L)
        }
    }

    fun stop() {
        val action = Runnable {
            if (activePipeline === this) {
                activePipeline = null
            }
            isActive = false
            isPausedForTts = false
            busyErrorStreak = 0
            noMatchStreak = 0
            mainHandler.removeCallbacksAndMessages(null)
            onListeningStateChanged(false)
            restoreChimeStreams()
            runCatching { speechRecognizer?.cancel() }
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run()
        } else {
            mainHandler.post(action)
        }
    }

    fun pauseForTts() {
        mainHandler.post {
            if (!isActive || isPausedForTts) return@post
            isPausedForTts = true
            mainHandler.removeCallbacksAndMessages(null)
            restoreChimeStreams()
            runCatching { speechRecognizer?.cancel() }
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
        }
    }

    fun resumeAfterTts() {
        mainHandler.post {
            if (!isActive || !isPausedForTts) return@post
            isPausedForTts = false
            beginSession(350L)
        }
    }

    private fun muteChimeStreams(mute: Boolean) {
        try {
            val direction = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
            if (mute && !isMutedForRestart) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, direction, 0)
                audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, direction, 0)
                isMutedForRestart = true
            } else if (!mute && isMutedForRestart) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, direction, 0)
                audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, direction, 0)
                isMutedForRestart = false
            }
        } catch (_: SecurityException) {
            // Some OEMs restrict DND stream changes without policy access
        }
    }

    private fun restoreChimeStreams() {
        muteChimeStreams(false)
    }

    private fun beginSession(delayMs: Long = 0L) {
        mainHandler.removeCallbacksAndMessages(null)
        if (!isActive || isPausedForTts) return

        mainHandler.postDelayed({
            if (!isActive || isPausedForTts) return@postDelayed
            val mode = audioManager.mode
            if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) {
                beginSession(1200L)
                return@postDelayed
            }

            runCatching { speechRecognizer?.cancel() }
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        busyErrorStreak = 0
                        restoreChimeStreams()
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        restoreChimeStreams()
                        if (!isActive || isPausedForTts) return
                        val delay = when (error) {
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                            SpeechRecognizer.ERROR_AUDIO -> {
                                busyErrorStreak++
                                if (busyErrorStreak >= 5) {
                                    busyErrorStreak = 0
                                    2500L
                                } else {
                                    1200L
                                }
                            }
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                                busyErrorStreak = 0
                                noMatchStreak++
                                when {
                                    noMatchStreak <= 1 -> 450L
                                    noMatchStreak <= 3 -> 900L
                                    else -> 1500L
                                }
                            }
                            SpeechRecognizer.ERROR_NETWORK,
                            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                            SpeechRecognizer.ERROR_SERVER -> {
                                busyErrorStreak = 0
                                forceOfflineStt = true
                                300L
                            }
                            else -> {
                                busyErrorStreak = 0
                                500L
                            }
                        }
                        beginSession(delay)
                    }
                    override fun onResults(results: Bundle?) {
                        restoreChimeStreams()
                        busyErrorStreak = 0
                        noMatchStreak = 0
                        if (isOnline()) forceOfflineStt = false
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val spoken = normalizeEvaTranscript(matches?.firstOrNull()?.trim().orEmpty())
                        if (spoken.isNotEmpty()) {
                            handleTranscript(spoken)
                        }
                        if (isActive && !isPausedForTts) beginSession(200L)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (partial.isNotEmpty()) onInterimResult(normalizeEvaTranscript(partial))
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
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 2500L)
                if (!isOnline() || forceOfflineStt) {
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                }
            }
            speechRecognizer?.startListening(intent)
            mainHandler.postDelayed({ restoreChimeStreams() }, 500L)
        }, delayMs)
    }

    private fun normalizeEvaTranscript(raw: String): String {
        return raw.replace(Regex("^(?:युवा|इवा|ईवा|एवा|एवं)(?=[\\s,:\\-]|$)"), "Eva")
            .replace(Regex("\\b(?:युवा|इवा|ईवा|एवा|एवं)\\b"), "Eva")
            .trim()
    }

    private fun handleTranscript(spoken: String) {
        val lower = spoken.lowercase().trim()
        for (variant in wakeVariants) {
            if (lower == variant || lower.startsWith(variant + " ") || lower.startsWith(variant + ",")) {
                val stripped = spoken.drop(variant.length).trimStart(' ', ',', ':', '-')
                onFinalCommand(if (stripped.isNotEmpty()) stripped else spoken)
                return
            }
        }
        if (!wakeWordOnly) {
            onFinalCommand(spoken)
        }
    }
}
