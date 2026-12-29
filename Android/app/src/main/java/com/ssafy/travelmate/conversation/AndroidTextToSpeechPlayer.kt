package com.ssafy.travelmate.conversation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

class AndroidTextToSpeechPlayer(private val context: Context) : TextToSpeechPlayer {
    override val maxInputLength get() = TextToSpeech.getMaxSpeechInputLength()
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private var engine: TextToSpeech? = null
    private var callback: ((PlayerEvent) -> Unit)? = null
    private var engineId = 0L
    private var utteranceId = 0L
    private val playing = mutableSetOf<String>()
    private var focusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var focusRequest: AudioFocusRequest? = null

    override fun prepare(onEvent: (PlayerEvent) -> Unit) {
        val id = ++engineId
        callback = onEvent
        try {
            engine = TextToSpeech(context) { status ->
                main.post {
                    if (id == engineId) onInitialized(status)
                }
            }
        } catch (_: RuntimeException) {
            onEvent(PlayerEvent.UNAVAILABLE)
        }
    }

    private fun onInitialized(status: Int) {
        val tts = engine
        if (tts == null || status != TextToSpeech.SUCCESS) {
            callback?.invoke(PlayerEvent.UNAVAILABLE)
            return
        }
        val readiness = try {
            when {
                tts.setLanguage(Locale.KOREA) < TextToSpeech.LANG_AVAILABLE -> PlayerEvent.NO_KOREAN
                tts.setAudioAttributes(attributes) != TextToSpeech.SUCCESS -> PlayerEvent.UNAVAILABLE
                tts.setOnUtteranceProgressListener(progress) != TextToSpeech.SUCCESS -> PlayerEvent.UNAVAILABLE
                else -> PlayerEvent.READY
            }
        } catch (_: RuntimeException) {
            PlayerEvent.UNAVAILABLE
        }
        callback?.invoke(readiness)
    }

    override fun speak(parts: List<String>) {
        if (parts.isEmpty()) return
        val tts = engine
        val focused = try {
            tts != null && acquireFocus()
        } catch (_: RuntimeException) {
            false
        }
        if (tts == null || !focused) {
            callback?.invoke(PlayerEvent.UNAVAILABLE)
            return
        }
        for (part in parts) {
            val id = (++utteranceId).toString()
            playing.add(id)
            val status = try {
                tts.speak(part, TextToSpeech.QUEUE_ADD, null, id)
            } catch (_: RuntimeException) {
                TextToSpeech.ERROR
            }
            if (status != TextToSpeech.SUCCESS) {
                stop()
                callback?.invoke(PlayerEvent.UNAVAILABLE)
                return
            }
        }
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String) = Unit

        override fun onDone(utteranceId: String) {
            main.post {
                if (playing.remove(utteranceId) && playing.isEmpty()) {
                    abandonFocus()
                    callback?.invoke(PlayerEvent.FINISHED)
                }
            }
        }

        @Deprecated("Deprecated in Android")
        override fun onError(utteranceId: String) {
            main.post {
                if (utteranceId in playing) {
                    stop()
                    callback?.invoke(PlayerEvent.UNAVAILABLE)
                }
            }
        }

        override fun onStop(utteranceId: String, interrupted: Boolean) {
            main.post {
                if (utteranceId in playing) {
                    stop()
                    callback?.invoke(PlayerEvent.INTERRUPTED)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireFocus(): Boolean {
        if (focusListener != null) return true
        val manager = audio ?: return false
        val listener = object : AudioManager.OnAudioFocusChangeListener {
            override fun onAudioFocusChange(change: Int) {
                if (change < 0 && focusListener === this) {
                    stop()
                    callback?.invoke(PlayerEvent.INTERRUPTED)
                }
            }
        }
        val gain = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(gain)
                .setAudioAttributes(attributes)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(listener, main)
                .build()
            val result = manager.requestAudioFocus(request)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focusRequest = request
            result
        } else {
            manager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, gain)
        }
        if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focusListener = listener
        return true
    }

    @Suppress("DEPRECATION")
    private fun abandonFocus() {
        val listener = focusListener ?: return
        focusListener = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audio?.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            audio?.abandonAudioFocus(listener)
        }
    }

    override fun stop() {
        if (playing.isEmpty()) return
        playing.clear()
        try {
            engine?.stop()
        } finally {
            abandonFocus()
        }
    }

    override fun shutdown() {
        engineId++
        callback = null
        stop()
        engine?.shutdown()
        engine = null
    }
}
