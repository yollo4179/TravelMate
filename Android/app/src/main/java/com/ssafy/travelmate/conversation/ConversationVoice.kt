package com.ssafy.travelmate.conversation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

interface SpeechToText {
    fun start(onEvent: (RecognitionEvent) -> Unit)
    fun stop()
}

sealed interface RecognitionEvent {
    data class Partial(val text: String) : RecognitionEvent
    data class Final(val text: String) : RecognitionEvent
    data class Failure(val reason: RecognitionFailure) : RecognitionEvent
}

enum class RecognitionFailure(val message: String) {
    PERMISSION("마이크 권한이 없어 음성 입력을 사용할 수 없습니다."),
    SETTINGS("기기 설정에서 TravelMate의 마이크 권한을 켜 주세요."),
    SERVICE("기기에서 음성 인식 서비스를 사용할 수 없습니다."),
    NO_SPEECH("말소리를 듣지 못했습니다. 다시 말씀해 주세요."),
    NETWORK("음성 인식 중 네트워크 오류가 발생했습니다."),
    OTHER("음성을 인식하지 못했습니다. 다시 시도해 주세요.")
}

interface TextToSpeechPlayer {
    val maxInputLength: Int
    fun prepare(onEvent: (PlayerEvent) -> Unit)
    fun speak(parts: List<String>)
    fun stop()
    fun shutdown()
}

enum class PlayerEvent { READY, FINISHED, INTERRUPTED, NO_KOREAN, UNAVAILABLE }
enum class MicrophoneState { IDLE, REQUESTING_PERMISSION, LISTENING }
enum class ReadingState { OFF, PREPARING, READY, PLAYING, PAUSED }

data class VoiceState(
    val microphone: MicrophoneState = MicrophoneState.IDLE,
    val partial: String = "",
    val reading: ReadingState = ReadingState.OFF,
    val message: String = ""
) {
    val readingEnabled get() = reading != ReadingState.OFF
}

internal const val MAX_DRAFT_LENGTH = 4000

internal fun appendSpeech(draft: String, spoken: String): String {
    val text = spoken.trim()
    if (text.isEmpty()) return draft
    val prefix = draft.trimEnd().let { if (it.isEmpty()) "" else "$it " }
    val remaining = MAX_DRAFT_LENGTH - prefix.length
    if (remaining <= 0) return draft
    val end = safeEnd(text, 0, remaining)
    return if (end == 0) draft else prefix + text.substring(0, end)
}

private fun safeEnd(text: String, start: Int, limit: Int): Int {
    val end = start + minOf(text.length - start, limit)
    return if (end < text.length && end > start && text[end - 1].isHighSurrogate() &&
        text[end].isLowSurrogate()
    ) end - 1 else end
}

internal fun speechParts(text: String, limit: Int): List<String> {
    require(limit >= 2)
    val parts = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        val end = safeEnd(text, start, limit)
        parts.add(text.substring(start, end))
        start = end
    }
    return parts
}

internal class ConversationVoice(
    private val recognizer: SpeechToText,
    private val player: TextToSpeechPlayer,
    private val append: (String) -> Unit
) {
    private val _state = MutableStateFlow(VoiceState())
    val state = _state.asStateFlow()
    private var visible = false
    private var recognitionId = 0L
    private var engineId = 0L
    private var permissionBlocked = false
    private val pending = mutableListOf<String>()

    fun onVisible() {
        visible = true
        if (_state.value.reading == ReadingState.PAUSED) prepare()
    }

    fun onHidden() {
        visible = false
        stopInput()
        releasePlayer()
        _state.update { it.copy(reading = if (it.readingEnabled) ReadingState.PAUSED else ReadingState.OFF) }
    }

    fun microphonePressed(granted: Boolean): Boolean {
        if (!visible) return false
        val current = _state.value
        if (current.microphone == MicrophoneState.LISTENING) {
            stopInput()
            append(current.partial)
            return false
        }
        if (current.microphone == MicrophoneState.REQUESTING_PERMISSION) return false
        stopReading()
        _state.update { it.copy(message = "") }
        if (granted) {
            startListening()
            return false
        }
        if (permissionBlocked) {
            showFailure(RecognitionFailure.SETTINGS)
            return false
        }
        _state.update { it.copy(microphone = MicrophoneState.REQUESTING_PERMISSION) }
        return true
    }

    fun permissionResult(granted: Boolean, canAskAgain: Boolean) {
        if (_state.value.microphone != MicrophoneState.REQUESTING_PERMISSION) return
        if (granted) {
            startListening()
            return
        }
        permissionBlocked = !canAskAgain
        showFailure(if (permissionBlocked) RecognitionFailure.SETTINGS else RecognitionFailure.PERMISSION)
    }

    private fun startListening() {
        permissionBlocked = false
        val id = ++recognitionId
        _state.update { it.copy(microphone = MicrophoneState.LISTENING, partial = "") }
        recognizer.start { event ->
            if (id != recognitionId) return@start
            when (event) {
                is RecognitionEvent.Partial -> _state.update { it.copy(partial = event.text) }
                is RecognitionEvent.Final -> {
                    stopInput()
                    if (event.text.isBlank()) showFailure(RecognitionFailure.NO_SPEECH)
                    else append(event.text)
                }
                is RecognitionEvent.Failure -> {
                    stopInput()
                    showFailure(event.reason)
                }
            }
        }
    }

    private fun showFailure(reason: RecognitionFailure) {
        _state.update { it.copy(microphone = MicrophoneState.IDLE, partial = "", message = reason.message) }
    }

    private fun stopInput() {
        val current = _state.value.microphone
        if (current == MicrophoneState.IDLE) return
        recognitionId++
        _state.update { it.copy(microphone = MicrophoneState.IDLE, partial = "") }
        if (current == MicrophoneState.LISTENING) recognizer.stop()
    }

    fun stopForTurn() {
        stopInput()
        stopReading()
    }

    fun toggleReading() {
        if (!visible) return
        if (_state.value.readingEnabled) {
            releasePlayer()
            _state.update { it.copy(reading = ReadingState.OFF) }
        } else {
            _state.update { it.copy(message = "") }
            prepare()
        }
    }

    private fun prepare() {
        val id = ++engineId
        _state.update { it.copy(reading = ReadingState.PREPARING) }
        player.prepare { event ->
            if (id != engineId) return@prepare
            when (event) {
                PlayerEvent.READY -> {
                    _state.update { it.copy(reading = ReadingState.READY) }
                    playPending()
                }
                PlayerEvent.FINISHED, PlayerEvent.INTERRUPTED -> {
                    _state.update { it.copy(reading = ReadingState.READY) }
                }
                PlayerEvent.NO_KOREAN, PlayerEvent.UNAVAILABLE -> {
                    releasePlayer()
                    val message = if (event == PlayerEvent.NO_KOREAN) {
                        "한국어 음성이 없습니다. 기기 설정에서 한국어 음성을 설치해 주세요."
                    } else "기기에서 음성 읽기 기능을 사용할 수 없습니다."
                    _state.update { it.copy(reading = ReadingState.OFF, message = message) }
                }
            }
        }
    }

    fun readVerified(lines: List<String>) {
        if (!visible || !_state.value.readingEnabled || _state.value.microphone != MicrophoneState.IDLE) return
        pending.addAll(lines.filter { it.isNotBlank() })
        if (_state.value.reading != ReadingState.PREPARING) playPending()
    }

    private fun playPending() {
        if (pending.isEmpty()) return
        val parts = pending.flatMap { speechParts(it, player.maxInputLength) }
        pending.clear()
        _state.update { it.copy(reading = ReadingState.PLAYING) }
        player.speak(parts)
    }

    private fun stopReading() {
        pending.clear()
        if (_state.value.reading == ReadingState.PLAYING) {
            _state.update { it.copy(reading = ReadingState.READY) }
            player.stop()
        }
    }

    private fun releasePlayer() {
        engineId++
        pending.clear()
        if (_state.value.readingEnabled && _state.value.reading != ReadingState.PAUSED) {
            player.stop()
            player.shutdown()
        }
    }
}
