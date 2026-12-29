package com.ssafy.travelmate.conversation

import android.content.Context
import android.content.Intent as AndroidIntent
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.MainThread
import java.util.Locale

class AndroidSpeechToText(private val context: Context) : SpeechToText {
    private var active: SpeechRecognizer? = null

    @MainThread
    override fun start(onEvent: (RecognitionEvent) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper())
        stop()
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onEvent(RecognitionEvent.Failure(RecognitionFailure.SERVICE))
                return
            }
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            active = recognizer
            recognizer.setRecognitionListener(Listener { event ->
                if (active === recognizer) onEvent(event)
            })
            val intent = AndroidIntent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.KOREA.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            recognizer.startListening(intent)
        } catch (_: SecurityException) {
            onEvent(RecognitionEvent.Failure(RecognitionFailure.PERMISSION))
        } catch (_: RuntimeException) {
            onEvent(RecognitionEvent.Failure(RecognitionFailure.SERVICE))
        }
    }

    @MainThread
    override fun stop() {
        check(Looper.myLooper() == Looper.getMainLooper())
        val recognizer = active ?: return
        active = null
        try {
            recognizer.cancel()
        } finally {
            recognizer.destroy()
        }
    }

    private class Listener(private val emit: (RecognitionEvent) -> Unit) : RecognitionListener {
        override fun onPartialResults(results: Bundle?) {
            emit(RecognitionEvent.Partial(results.firstText()))
        }

        override fun onResults(results: Bundle?) {
            emit(RecognitionEvent.Final(results.firstText()))
        }

        override fun onError(error: Int) {
            val reason = when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> RecognitionFailure.PERMISSION
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_NO_MATCH -> RecognitionFailure.NO_SPEECH
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> RecognitionFailure.NETWORK
                SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> RecognitionFailure.SERVICE
                else -> RecognitionFailure.OTHER
            }
            emit(RecognitionEvent.Failure(reason))
        }

        private fun Bundle?.firstText(): String =
            this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}
