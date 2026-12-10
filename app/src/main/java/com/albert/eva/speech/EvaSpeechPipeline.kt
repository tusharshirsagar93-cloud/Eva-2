package com.albert.eva.speech

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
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
    private var speechRecognizer: SpeechRecognizer? = null
    private var isActive = false
    private var isMutedForRestart = false

    private val wakeVariants = listOf(
        "hello eva", "hey eva", "ok eva", "eva",
        "привет ева", "ева",
        "हेलो एवा", "हेलो एवं", "हेलो युवा", "हेल्लो एवा", "हेल्लो इवा", "एवा", "एवं"
    )

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onErrorMessage("SpeechRecognizer unavailable on this device.")
            return
        }
        isActive = true
        onListeningStateChanged(true)
        beginSession()
    }

    fun stop() {
        isActive = false
        onListeningStateChanged(false)
        restoreChimeStreams()
        speechRecognizer?.destroy()
        speechRecognizer = null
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

    private fun beginSession() {
        if (!isActive) return
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    restoreChimeStreams()
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {
                    if (isActive) beginSession()
                }
                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spoken = matches?.firstOrNull()?.trim().orEmpty()
                    if (spoken.isNotEmpty()) {
                        handleTranscript(spoken)
                    }
                    if (isActive) beginSession()
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) onInterimResult(partial)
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
        if (!wakeWordOnly) {
            onFinalCommand(spoken)
        }
    }
}
