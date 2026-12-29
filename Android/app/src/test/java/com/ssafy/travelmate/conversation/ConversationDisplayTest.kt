package com.ssafy.travelmate.conversation

import com.google.gson.JsonParser
import com.ssafy.travelmate.common.components.base.RIBBONS
import com.ssafy.travelmate.common.components.base.ribbonHeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationDisplayTest {
    @Test
    fun pinsIncludeBothSectionsOnceAndExcludeInvalidCoordinates() {
        val reply = Reply(JsonParser.parseString("""{
            "type":"PLACES",
            "items":[{"placeId":1,"latitude":37.5,"longitude":126.9},{"placeId":2}],
            "partlyConfirmed":{"items":[{"placeId":1,"latitude":37.6,"longitude":127.1},
                {"placeId":3,"latitude":37.4,"longitude":126.8},{"placeId":4,"latitude":95,"longitude":126}]}
        }""").asJsonObject)
        assertEquals(listOf(1L, 3L), reply.mapPlaces().map { it.placeId })
        assertEquals(37.5, reply.mapPlaces().first().latitude)
        assertEquals(emptyList<Place>(), null.mapPlaces())
    }

    @Test
    fun notesKeepServerTextAndOrder() {
        val reply = Reply(JsonParser.parseString("""{
            "type":"PLACES","items":[{"placeId":1}],
            "placeNotes":[{"placeId":1,"lines":[
                {"kind":"CONFIRMED","text":"확인했어요","citations":[]},
                {"kind":"UNCERTAIN","text":"비슷한 말이 있어요","citations":[]},
                {"kind":"CAUTION","text":"꼭 확인하세요","citations":[]}]}]
        }""").asJsonObject)
        val lines = placeTexts(null, reply.notes.single().lines).lines
        assertEquals(listOf("확인했어요", "비슷한 말이 있어요", "꼭 확인하세요"), lines.map { it.text })
    }

    @Test
    fun detailUsesNotesOfTheSectionThePlaceIsIn() {
        val reply = Reply(JsonParser.parseString("""{
            "type":"PLACES","items":[{"placeId":1,"name":"종묘"}],
            "placeNotes":[{"placeId":1,"lines":[{"kind":"REASON","text":"조용해요","citations":[]}]}],
            "partlyConfirmed":{"items":[{"placeId":2,"name":"낙산공원","description":"성곽 옆 공원이다."}],
                "placeNotes":[{"placeId":2,"lines":[{"kind":"UNCERTAIN","text":"경사가 있을 수 있어요","citations":[]}]}]}
        }""").asJsonObject)
        assertEquals("조용해요", reply.placeDetail(1)?.texts?.lines?.single()?.text)
        val partly = requireNotNull(reply.placeDetail(2))
        assertEquals("낙산공원", partly.place.name)
        assertEquals("경사가 있을 수 있어요", partly.texts.lines.single().text)
        assertEquals("성곽 옆 공원이다.", partly.texts.introduction)
        assertNull(reply.placeDetail(3))
        assertNull(reply.placeDetail(null))
        assertNull(null.placeDetail(1))
    }

    @Test
    fun cardKeepsFirstLineAndOneWarning() {
        fun line(kind: String, text: String) = NoteLine(kind, text, emptyList())
        val reason = line("REASON", "조용해요")
        val confirmed = line("CONFIRMED", "산책로 확인")
        val caution = line("CAUTION", "경사가 있어요")
        val uncertain = line("UNCERTAIN", "야간은 몰라요")
        assertEquals(listOf(reason, caution), cardLines(listOf(reason, confirmed, caution, uncertain)))
        assertEquals(listOf(caution, uncertain), cardLines(listOf(caution, uncertain)))
        assertEquals(listOf(reason), cardLines(listOf(reason, confirmed)))
        assertTrue(cardLines(emptyList()).isEmpty())
    }

    @Test
    fun waveStaysInsideItsBox() {
        RIBBONS.forEach { ribbon ->
            for (place in 0..20) for (phase in 0..60) {
                assertTrue(ribbonHeight(ribbon, place / 20f, phase / 10f) in 0f..1f)
            }
            assertEquals(0f, ribbonHeight(ribbon, 0f, 1f), 0.001f)
            assertEquals(0f, ribbonHeight(ribbon, 1f, 1f), 0.001f)
        }
    }
}
