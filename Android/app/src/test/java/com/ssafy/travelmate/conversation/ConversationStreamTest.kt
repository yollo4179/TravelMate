package com.ssafy.travelmate.conversation

import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ConversationStreamTest {
    @Test
    fun splitUtf8AndCrlfDeliverEachFrameBeforeNextRead() {
        val bytes = Buffer().writeUtf8(
            "event: ANSWER_DELTA\r\ndata: \"안녕\"\r\n\r\n" +
                "event: COMPLETE\ndata: {\"termination\":\ndata: \"COMPLETED\"}\n\n"
        )
        val source = object : ForwardingSource(bytes) {
            override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, 1)
        }.buffer()
        val observed = mutableListOf<StreamEvent>()
        readConversationEvents(source) {
            if (it.type == EventType.ANSWER_DELTA) assertTrue(bytes.size > 0)
            observed.add(it)
        }
        assertEquals("안녕", observed.first().payload.asString)
        assertEquals(EventType.COMPLETE, observed.last().type)
        assertEquals("COMPLETED", observed.last().payload.asJsonObject.string("termination"))
    }

    @Test
    fun incompleteUnknownAndErrorEventsFail() {
        val failures = mapOf(
            "" to INTERRUPTED,
            "event: COMPLETE\ndata: {}\n" to INTERRUPTED,
            "event: ERROR\ndata: {\"message\":\"failed\"}\n\n" to STREAM_FAILURE,
            "event: OTHER\ndata: {}\n\n" to "알 수 없는 응답을 받았습니다."
        )
        failures.forEach { (frame, expected) ->
            val error = assertThrows(IOException::class.java) {
                readConversationEvents(Buffer().writeUtf8(frame)) {}
            }
            assertEquals(expected, error.message)
        }
    }

    @Test
    fun partialTextNeverShowsKeysOrIncompleteEscapes() {
        val text = "궁궐 \"안내\"\n안녕 👋"
        val encoded = Gson().toJson(mapOf("message" to text, "citations" to emptyList<String>()))
        (0..encoded.length).forEach { length ->
            assertTrue(text.startsWith(partialAnswerMessage(encoded.take(length))))
        }
        assertEquals(text, partialAnswerMessage(encoded))
        val reordered = """{"citations":[{"quote":"message: }"}],"message":"\uAD81\uD83D\uDC4B"}"""
        assertEquals("궁👋", partialAnswerMessage(reordered))
        assertEquals("", partialAnswerMessage("""{"message":"\uAD"""))
        assertEquals("", partialAnswerMessage("""{"message":"\uD83D"""))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RecommendationJobTest {
    private fun running(items: Boolean = true, answer: JsonObject? = null): JsonObject {
        val job = json("""{"status":"RUNNING","preview":{"type":"PLACES","items":[]}}""")
        val preview = job.getAsJsonObject("preview")
        if (items) preview.getAsJsonArray("items").add(json("""{"placeId":1}"""))
        if (answer != null) preview.add("answer", answer)
        return job
    }

    @Test
    fun showsCardsThenConfirmedOnceThenFinalIncludingEmptyConfirmedList() = runTest {
        listOf(true, false).forEach { hasItems ->
            val confirmed = answer("확인된 답", ReplyType.PLACES)
            if (hasItems) confirmed.getAsJsonArray("items").add(json("""{"placeId":1}"""))
            val finished = confirmed.deepCopy().apply {
                add("partlyConfirmed", json("""{"items":[{"placeId":2}],"placeNotes":[]}"""))
            }
            val jobs = listOf(
                json("""{"status":"QUEUED"}""").apply { add("preview", running().get("preview")) },
                running(hasItems),
                running(hasItems, confirmed),
                running(hasItems, confirmed),
                json("""{"status":"SUCCEEDED"}""").apply { add("result", finished) }
            ).iterator()
            val events = mutableListOf<String>()
            val result = followJob(
                readJob = { jobs.next() },
                catalog = testCatalog,
                onCards = { events.add("cards") },
                onConfirmed = { events.add(it.message) }
            )
            assertEquals(if (hasItems) listOf("cards", "확인된 답") else listOf("확인된 답"), events)
            assertSame(finished, result.result?.raw)
        }
    }

    @Test
    fun confirmedAnswerSurvivesFailureExceptionAndTimeout() = runTest {
        val confirmed = answer("확인된 답")
        val failures = listOf<suspend () -> JsonObject>(
            { json("""{"status":"FAILED"}""") },
            { throw IOException("network") },
            { running(answer = confirmed) }
        )
        failures.forEach { after ->
            var first = true
            val result = followJob(
                readJob = {
                    if (first) {
                        first = false
                        running(answer = confirmed)
                    } else after()
                },
                catalog = testCatalog,
                onCards = { fail() },
                onConfirmed = { assertSame(confirmed, it.raw) }
            )
            assertSame(confirmed, result.result?.raw)
        }
    }

    @Test
    fun failsBeforeConfirmedAndDoesNotAcceptPreviewFromFailedJob() = runTest {
        val failure = json("""{"status":"FAILED","errorMessage":"실패"}""")
        failure.add("preview", running(answer = answer()).get("preview"))
        val outcome = followJob({ failure }, testCatalog, { fail() }, { fail() })
        assertNull(outcome.result)
        assertEquals("실패", outcome.error)
        var first = true
        val network = runCatching {
            followJob(
                readJob = {
                    if (!first) throw IOException("network")
                    first = false
                    running()
                },
                catalog = testCatalog,
                onCards = {},
                onConfirmed = { fail() }
            )
        }.exceptionOrNull()
        assertTrue(network is IOException)
    }

    @Test
    fun pollsEveryHalfSecondAndStopsAtThreeMinutes() = runTest {
        var reads = 0
        val job = async {
            followJob(
                readJob = {
                    reads++
                    json("""{"status":"RUNNING"}""")
                },
                catalog = testCatalog,
                onCards = { fail() },
                onConfirmed = { fail() }
            )
        }
        runCurrent()
        assertEquals(1, reads)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(2, reads)
        advanceTimeBy(179500)
        runCurrent()
        assertEquals(360, reads)
        val outcome = job.await()
        assertNull(outcome.result)
        assertTrue(outcome.error.orEmpty().contains("늦어지고"))
    }

    @Test
    fun cancellationPropagatesAfterConfirmed() = runTest {
        val job = async {
            followJob({ running(answer = answer()) }, testCatalog, { fail() }, {})
        }
        runCurrent()
        job.cancelAndJoin()
        assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
    }
}
