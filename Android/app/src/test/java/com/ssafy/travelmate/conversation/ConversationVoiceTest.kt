package com.ssafy.travelmate.conversation

import org.junit.Assert.*
import org.junit.Test

internal class FakeSpeechToText : SpeechToText {
    val callbacks = mutableListOf<(RecognitionEvent) -> Unit>()
    var stopCount = 0
        private set

    override fun start(onEvent: (RecognitionEvent) -> Unit) {
        callbacks.add(onEvent)
    }

    fun emit(event: RecognitionEvent) = callbacks.last()(event)

    override fun stop() {
        stopCount++
    }
}

internal class FakeTextToSpeechPlayer(override val maxInputLength: Int = MAX_DRAFT_LENGTH) : TextToSpeechPlayer {
    val spoken = mutableListOf<String>()
    val callbacks = mutableListOf<(PlayerEvent) -> Unit>()
    var stopCount = 0
        private set
    var shutdownCount = 0
        private set

    override fun prepare(onEvent: (PlayerEvent) -> Unit) {
        callbacks.add(onEvent)
    }

    fun emit(event: PlayerEvent) = callbacks.last()(event)

    override fun speak(parts: List<String>) {
        spoken.addAll(parts)
    }

    override fun stop() {
        stopCount++
    }

    override fun shutdown() {
        shutdownCount++
    }
}

class ConversationVoiceTest {
    private val recognizer = FakeSpeechToText()
    private val player = FakeTextToSpeechPlayer(maxInputLength = 3)
    private var draft = ""
    private val voice = ConversationVoice(recognizer, player) { draft = appendSpeech(draft, it) }
    private val state get() = voice.state.value

    @Test
    fun permissionIsRequestedOnlyOnPressAndPermanentDenialShowsSettings() {
        voice.onVisible()
        assertEquals(VoiceState(), state)
        assertTrue(recognizer.callbacks.isEmpty())
        assertTrue(voice.microphonePressed(granted = false))
        assertEquals(MicrophoneState.REQUESTING_PERMISSION, state.microphone)
        assertFalse(voice.microphonePressed(granted = false))
        voice.permissionResult(granted = false, canAskAgain = true)
        assertEquals(RecognitionFailure.PERMISSION.message, state.message)
        assertTrue(voice.microphonePressed(granted = false))
        voice.permissionResult(granted = false, canAskAgain = false)
        assertEquals(RecognitionFailure.SETTINGS.message, state.message)
        assertFalse(voice.microphonePressed(granted = false))
        assertTrue(recognizer.callbacks.isEmpty())
        voice.microphonePressed(granted = true)
        assertEquals(MicrophoneState.LISTENING, state.microphone)
        assertEquals("", state.message)
    }

    @Test
    fun manualStopUsesLatestPartialOnceAndIgnoresOldCallbacksEvenAfterRestart() {
        voice.onVisible()
        voice.microphonePressed(granted = true)
        val first = recognizer.callbacks.single()
        first(RecognitionEvent.Partial("서울"))
        first(RecognitionEvent.Partial("서울 여행"))
        voice.microphonePressed(granted = true)
        assertEquals("서울 여행", draft)
        assertEquals(MicrophoneState.IDLE, state.microphone)
        assertEquals("", state.partial)
        assertEquals(1, recognizer.stopCount)
        voice.microphonePressed(granted = true)
        first(RecognitionEvent.Final("늦은 결과"))
        first(RecognitionEvent.Failure(RecognitionFailure.NETWORK))
        assertEquals(MicrophoneState.LISTENING, state.microphone)
        recognizer.emit(RecognitionEvent.Final("추천"))
        recognizer.emit(RecognitionEvent.Final("추천"))
        assertEquals("서울 여행 추천", draft)
        assertEquals(2, recognizer.stopCount)
    }

    @Test
    fun recognitionErrorsClearPartialAndHaveDifferentMessages() {
        voice.onVisible()
        val messages = RecognitionFailure.entries.map { reason ->
            voice.microphonePressed(granted = true)
            recognizer.emit(RecognitionEvent.Partial("일부"))
            recognizer.emit(RecognitionEvent.Failure(reason))
            assertEquals(MicrophoneState.IDLE, state.microphone)
            assertEquals("", state.partial)
            assertEquals(reason.message, state.message)
            state.message
        }
        assertEquals(messages.size, messages.distinct().size)
        assertTrue(messages.all { it.isNotBlank() })
        voice.microphonePressed(granted = true)
        recognizer.emit(RecognitionEvent.Final("  "))
        assertEquals(RecognitionFailure.NO_SPEECH.message, state.message)
        assertEquals("", draft)
    }

    @Test
    fun hiddenScreenDiscardsPartialAndLatePermissionOrRecognition() {
        voice.onVisible()
        voice.microphonePressed(granted = false)
        voice.onHidden()
        voice.permissionResult(granted = true, canAskAgain = false)
        assertTrue(recognizer.callbacks.isEmpty())
        voice.onVisible()
        voice.microphonePressed(granted = true)
        recognizer.emit(RecognitionEvent.Partial("일부"))
        voice.onHidden()
        recognizer.emit(RecognitionEvent.Final("늦은 결과"))
        assertEquals(1, recognizer.stopCount)
        assertEquals("", draft)
        assertEquals(VoiceState(), state)
    }

    @Test
    fun preparationKeepsCutsInOrderAndSplitsWithoutBreakingSurrogates() {
        voice.onVisible()
        voice.readVerified(listOf("지난 대화"))
        voice.toggleReading()
        assertEquals(ReadingState.PREPARING, state.reading)
        voice.readVerified(listOf("한글🌲", "산책"))
        voice.readVerified(listOf("다음"))
        assertTrue(player.spoken.isEmpty())
        player.emit(PlayerEvent.READY)
        assertEquals(listOf("한글", "🌲", "산책", "다음"), player.spoken)
        assertEquals(ReadingState.PLAYING, state.reading)
        player.emit(PlayerEvent.FINISHED)
        assertEquals(ReadingState.READY, state.reading)
        voice.readVerified(listOf("끝"))
        player.emit(PlayerEvent.INTERRUPTED)
        assertEquals(ReadingState.READY, state.reading)
    }

    @Test
    fun stopsClearQueuedLinesBeforePreparationAndIgnoreOldEngineCallbacks() {
        voice.onVisible()
        voice.toggleReading()
        voice.readVerified(listOf("이전"))
        voice.stopForTurn()
        voice.readVerified(listOf("새 답"))
        voice.microphonePressed(granted = true)
        player.emit(PlayerEvent.READY)
        assertTrue(player.spoken.isEmpty())
        voice.stopForTurn()
        voice.toggleReading()
        voice.toggleReading()
        voice.readVerified(listOf("이전"))
        val old = player.callbacks.last()
        voice.onHidden()
        assertEquals(ReadingState.PAUSED, state.reading)
        voice.onVisible()
        old(PlayerEvent.READY)
        old(PlayerEvent.NO_KOREAN)
        assertEquals(ReadingState.PREPARING, state.reading)
        player.emit(PlayerEvent.READY)
        assertTrue(player.spoken.isEmpty())
        assertEquals(2, player.shutdownCount)
    }

    @Test
    fun microphoneNewQuestionToggleAndLeavingStopPlayback() {
        voice.onVisible()
        voice.toggleReading()
        player.emit(PlayerEvent.READY)
        voice.readVerified(listOf("첫 답"))
        voice.microphonePressed(granted = true)
        assertEquals(1, player.stopCount)
        assertEquals(ReadingState.READY, state.reading)
        voice.stopForTurn()
        assertEquals(1, recognizer.stopCount)
        voice.readVerified(listOf("둘째"))
        voice.stopForTurn()
        assertEquals(2, player.stopCount)
        voice.readVerified(listOf("셋째"))
        voice.toggleReading()
        assertEquals(3, player.stopCount)
        assertEquals(ReadingState.OFF, state.reading)
        voice.toggleReading()
        player.emit(PlayerEvent.READY)
        voice.readVerified(listOf("넷째"))
        voice.onHidden()
        assertEquals(4, player.stopCount)
        assertEquals(2, player.shutdownCount)
        assertTrue(state.readingEnabled)
    }

    @Test
    fun missingKoreanOrUnavailableEngineTurnsReadingOffAndShowsGuidance() {
        voice.onVisible()
        for (failure in listOf(PlayerEvent.NO_KOREAN, PlayerEvent.UNAVAILABLE)) {
            voice.toggleReading()
            voice.readVerified(listOf("대기"))
            player.emit(failure)
            assertEquals(ReadingState.OFF, state.reading)
            assertTrue(state.message.isNotBlank())
            if (failure == PlayerEvent.NO_KOREAN) assertTrue(state.message.contains("한국어"))
        }
        assertTrue(player.spoken.isEmpty())
        assertEquals(2, player.shutdownCount)
    }
}
