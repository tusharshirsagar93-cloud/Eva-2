package com.albert.eva.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

class EvaAudioRouter(
    private val context: Context,
    private val onReady: (Boolean) -> Unit
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    private var isInitialized = false
    var onSpeakingStateChanged: ((Boolean) -> Unit)? = null
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override fun onInit(status: Int) {
        isInitialized = status == TextToSpeech.SUCCESS
        if (isInitialized) {
            tts?.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            tts?.setPitch(1.15f)
            tts?.setSpeechRate(1.06f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { onSpeakingStateChanged?.invoke(true) }
                override fun onDone(utteranceId: String?) { onSpeakingStateChanged?.invoke(false) }
                override fun onError(utteranceId: String?) { onSpeakingStateChanged?.invoke(false) }
            })
        }
        onReady(isInitialized)
    }

    fun isBluetoothOrCarConnected(): Boolean {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }
    }

    fun speak(text: String, localeTag: String) {
        val engine = tts ?: return
        if (!isInitialized) return

        val targetLocale = if (localeTag == "ru-RU") Locale("ru", "RU") else Locale("hi", "IN")
        val selectedVoice = selectYoungFemaleVoice(engine, targetLocale)
        if (selectedVoice != null) {
            engine.voice = selectedVoice
        } else {
            val res = engine.setLanguage(targetLocale)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                val enIn = Locale("en", "IN")
                if (engine.isLanguageAvailable(enIn) >= TextToSpeech.LANG_AVAILABLE) {
                    engine.language = enIn
                } else {
                    engine.language = Locale.getDefault()
                }
            }
        }

        engine.setPitch(1.15f)
        engine.setSpeechRate(1.06f)

        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
        }
        onSpeakingStateChanged?.invoke(true)
        val rc = engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, "eva_${System.currentTimeMillis()}")
        if (rc == TextToSpeech.ERROR) onSpeakingStateChanged?.invoke(false)
    }

    private fun selectYoungFemaleVoice(engine: TextToSpeech, targetLocale: Locale): Voice? {
        val voices = engine.voices ?: return null
        val femaleHints = listOf("female", "sfg", "lekha", "swara", "aditi", "milena", "irina", "i-in", "r-ru")

        val exactLang = voices.filter { it.locale.language == targetLocale.language }
        val exactFemale = exactLang.firstOrNull { v ->
            val name = v.name.lowercase()
            !name.contains("male") && femaleHints.any { name.contains(it) }
        } ?: exactLang.firstOrNull { !it.name.lowercase().contains("male") }

        if (exactFemale != null) return exactFemale

        if (targetLocale.language == "hi") {
            val enInVoices = voices.filter {
                it.locale.language == "en" && it.locale.country.equals("IN", ignoreCase = true)
            }
            return enInVoices.firstOrNull { !it.name.lowercase().contains("male") } ?: enInVoices.firstOrNull()
        }
        return null
    }

    fun stop() {
        tts?.stop()
    }

    fun shutdown() {
        tts?.shutdown()
        tts = null
    }
}
