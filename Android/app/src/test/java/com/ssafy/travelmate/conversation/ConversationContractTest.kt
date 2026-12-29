package com.ssafy.travelmate.conversation

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.ssafy.travelmate.data.remote.dto.requests.plan.AreaType
import com.ssafy.travelmate.data.remote.dto.requests.plan.Coordinate
import com.ssafy.travelmate.data.remote.dto.requests.plan.TransportMode
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

internal val originals = File(System.getProperty("lili.originals", "../../Resouces/Images/LiLi"))
internal val testCatalog by lazy { LiLiCatalog.parse(originals.resolve("catalog.json").readText()) }
internal fun json(value: String): JsonObject = JsonParser.parseString(value).asJsonObject

internal fun answer(message: String = "확인한 원문입니다.", type: ReplyType = ReplyType.TEXT): JsonObject =
    json("""{"message":"$message","type":"${type.name}","intent":"RECOMMENDATION","emotion":"GUIDING",
        "items":[],"citations":[],"futureField":{"version":2}}""")

class ConversationContractTest {
    private val bounds = RadiusBounds(500, 10000)
    private val filters = SearchFilters(
        center = Position(37.58, 126.99),
        radius = 2000,
        useArea = true,
        region = "서울",
        city = "종로",
        category = "관광지",
        themes = "역사, 조용한 산책"
    )

    @Test
    fun searchFiltersUseOnlyExplicitAreaAndServerBounds() {
        val context = filters.context(bounds)
        assertEquals(Circle(AreaType.CIRCLE, Coordinate(37.58, 126.99), 2000), context.area)
        assertEquals("관광지", context.category)
        assertEquals(listOf("역사", "조용한 산책"), context.themes)
        assertNull(filters.copy(useArea = false).context(bounds).area)
        assertNull(filters.copy(useArea = false).context(null).area)
        assertThrows(IllegalArgumentException::class.java) { filters.context(null) }
        listOf(
            filters.copy(center = Position(91.0, 0.0)),
            filters.copy(center = Position(0.0, Double.NaN)),
            filters.copy(radius = 20),
            filters.copy(radius = 12000)
        ).forEach { assertThrows(IllegalArgumentException::class.java) { it.context(bounds) } }
        assertEquals(9000, filters.copy(radius = 9000).context(RadiusBounds(500, 9000)).area?.radiusMeters)
    }

    @Test
    fun planRequiresBothTimesAndPreservesExplicitWalkingPreferences() {
        val context = filters.context(bounds)
        assertNull(PlanningTimes().request(context))
        assertNull(PlanningTimes(startAt = "2027-01-15T10:00").request(context))
        val times = PlanningTimes("2027-01-15T10:00:00+09:00", "2027-01-15T12:00:00+09:00")
        val request = requireNotNull(times.request(context))
        assertEquals("2027-01-15T01:00:00.000Z", request.context.startAt)
        assertEquals(TransportMode.WALK, request.context.transportMode)
        assertEquals(context.themes, request.context.preferences.themes)
        assertTrue(request.requiredStops.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { times.request(context.copy(area = null)) }
        assertThrows(IllegalArgumentException::class.java) { times.copy(endAt = times.startAt).request(context) }
    }

    @Test
    fun validatesRequiredFieldsBeforeGsonCanCoerceThem() {
        val raw = answer()
        assertSame(raw, validateReply(raw, testCatalog).raw)
        listOf("message", "items", "citations", "emotion", "intent").forEach { key ->
            assertThrows(IllegalArgumentException::class.java) {
                validateReply(raw.deepCopy().apply { remove(key) }, testCatalog)
            }
            assertThrows(IllegalArgumentException::class.java) {
                validateReply(raw.deepCopy().apply { add(key, null) }, testCatalog)
            }
        }
        listOf(
            raw.deepCopy().apply { addProperty("message", 42) },
            raw.deepCopy().apply { addProperty("message", "  ") },
            raw.deepCopy().apply { add("items", JsonObject()) },
            raw.deepCopy().apply { add("citations", JsonObject()) },
            raw.deepCopy().apply { addProperty("emotion", "NOT_IN_CATALOG") },
            raw.deepCopy().apply { addProperty("intent", "AUTO") },
            raw.deepCopy().apply { addProperty("intent", "UNKNOWN") }
        ).forEach { assertThrows(IllegalArgumentException::class.java) { validateReply(it, testCatalog) } }
    }

    @Test
    fun fallbackIsExplainedExceptForSelfExplainedLimits() {
        val raw = answer().apply { addProperty("messageSource", "SERVER_FALLBACK") }
        assertTrue(validateReply(raw, testCatalog).fallback)
        listOf("DAILY_LIMIT", "CREDIT_EXHAUSTED").forEach { reason ->
            raw.addProperty("termination", reason)
            assertFalse(validateReply(raw, testCatalog).fallback)
        }
    }

    @Test
    fun catalogLinksEveryEmotionToAnOriginalImage() {
        assertEquals(10, testCatalog.assets.size)
        testCatalog.assets.values.forEach { asset ->
            val bytes = originals.resolve(asset.file).readBytes()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals(asset.sha256, digest)
            assertTrue(asset.usage.isNotBlank())
            assertTrue(asset.visual_description.isNotBlank())
        }
    }

    @Test
    fun displayedPlacesPreserveOrderAndAreNeverTruncated() {
        val places = listOf(Place(173), Place(188), Place(272))
        assertEquals(listOf(173L, 188L, 272L), displayedResult("result", places)?.placeIds)
        assertNull(displayedResult(null, places))
        assertNull(displayedResult("result", emptyList()))
        assertNull(displayedResult("result", List(MAX_DISPLAYED_PLACES + 1) { Place(it + 1L) }))
    }

    @Test
    fun cutsAndPlaceNotesStayWithTheirOwnCards() {
        val raw = answer(type = ReplyType.PLACES)
        assertEquals(listOf(Cut("확인한 원문입니다.", "GUIDING")), validateReply(raw, testCatalog).cuts)
        raw.add("dialogue", JsonParser.parseString(
            """[{"text":"찾았어!","emotion":"HAPPY"},{"text":"카드에서 봐 줘.","emotion":"GUIDING"}]"""
        ))
        raw.add("items", JsonParser.parseString("""[{"placeId":1}]"""))
        raw.add("placeNotes", JsonParser.parseString(
            """[{"placeId":1,"lines":[{"kind":"REASON","text":"조용해요.","citations":[]}]}]"""
        ))
        raw.add("partlyConfirmed", json("""{"items":[{"placeId":2}],"placeNotes":[{"placeId":2,"lines":[
            {"kind":"CONFIRMED","text":"확인: 공원","citations":[]},
            {"kind":"UNCERTAIN","text":"확실하지 않음: 산책","citations":[]},
            {"kind":"UNVERIFIED","text":"못 찾음: 조용한지","citations":[]}]}]}"""))
        val reply = validateReply(raw, testCatalog)
        assertEquals(listOf("찾았어!", "카드에서 봐 줘."), reply.cuts.map { it.text })
        assertEquals(1L, reply.places.single().placeId)
        assertEquals(2L, reply.partlyConfirmed?.items?.single()?.placeId)
        assertTrue(reply.notes.linesFor(2).isEmpty())
        assertEquals("조용해요.", reply.notes.linesFor(1).single().text)
        val lines = reply.partlyConfirmed?.placeNotes.linesFor(2)
        assertEquals(lines, placeTexts("나무가 많다.", lines).lines)
        assertTrue(reply.partlyConfirmed?.placeNotes.linesFor(1).isEmpty())
    }

    @Test
    fun labelsUseOnlyUnambiguousRegionsAndAppliedRanges() {
        assertEquals("중구", districtLabel("중"))
        assertEquals("종로구", districtLabel("종로"))
        assertEquals("종로구", districtLabel("종로구"))
        assertEquals("서울", areaLabel("서울", null))
        assertEquals("", districtLabel(""))
        val seoul = Region("서울", true, listOf("종로", "중"))
        val busan = Region("부산", true, listOf("중"))
        val district = LocationGuide(applied = AppliedLocation(LocationType.ADMIN_AREA, "중"))
        assertEquals("서울 중구 안", appliedLabel(district, listOf(seoul)))
        assertEquals("중구 안", appliedLabel(district, listOf(seoul, busan)))
        val station = LocationGuide(applied = AppliedLocation(LocationType.NAMED_PLACE, "홍대입구역", 1000))
        val current = LocationGuide(applied = AppliedLocation(LocationType.CURRENT_LOCATION, "현재 위치", 670, 10))
        assertEquals("현재 위치에서 걸어서 10분 안", appliedLabel(current))
        assertEquals("", appliedLabel(LocationGuide(status = LocationStatus.NEED_LOCATION)))
        assertEquals("모든 지역", scopeLabel(SearchFilters(), null))
        assertEquals("홍대입구역에서 1km 안", scopeLabel(SearchFilters(), station))
        assertEquals("서울 종로구", scopeLabel(filters.copy(useArea = false), null))
        val region = filters.copy(city = "")
        assertEquals("서울 전체 · 지도 핀 반경 2.0km 안", scopeLabel(region, null))
        assertEquals("서울 전체 · 홍대입구역에서 1km 안", scopeLabel(region, station))
        assertEquals("중구 안", scopeLabel(region, district))
    }

    @Test
    fun distancesUseServerValuesOrCurrentPosition() {
        val named = LocationGuide(applied = AppliedLocation(LocationType.NAMED_PLACE, "창경궁"))
        assertEquals("320m · 걸어서 약 7분", placeDistance(Place(1, distanceMeters = 320.0, walkMinutes = 7), named, null))
        assertEquals("1.2km", placeDistance(Place(1, distanceMeters = 1240.0), named, null))
        val current = LocationGuide(applied = AppliedLocation(LocationType.CURRENT_LOCATION, "현재 위치"))
        val place = Place(1, latitude = 37.57, longitude = 126.98)
        assertEquals("1.1km · 걸어서 약 22분", placeDistance(place, current, Position(37.56, 126.98)))
        assertEquals("", placeDistance(place, current, null))
    }

    @Test
    fun locationAndNextSearchChoicesAreExplicit() {
        assertNull(SearchLocation().orNull())
        val previous = PreviousSearch("job-1", "CONTEXT")
        assertEquals(previous, SearchLocation(previous = previous).orNull()?.previous)
        val guide = LocationGuide(
            choices = listOf(
                PlaceChoice("미타사", "중", 9, null),
                PlaceChoice("미타사(성동)", "성동", 135, null),
                PlaceChoice("시험카페 가나점", "중", null, "91")
            ),
            widerRadiusMeters = 2000
        )
        val choices = locationChoices(guide)
        assertEquals(listOf("미타사 (중구)", "미타사(성동)", "시험카페 가나점 (중구)", "2km로 넓혀서 찾기"), choices.map { it.label })
        assertEquals(9L, choices[0].location.selectedPlaceId)
        assertEquals("91", choices[2].location.kakaoPlaceId)
        assertEquals(2000, choices.last().location.radiusMeters)
        assertTrue(locationChoices(null).isEmpty())
        val raw = answer()
        assertTrue(Reply(raw).choices(emptyList()).isEmpty())
        raw.add("nextSearches", JsonParser.parseString(
            """[{"label":"비슷한 곳 보기","use":"SIMILAR_TYPES","placeTypes":["STREET"],"seenPlaceIds":[]}]"""
        ))
        assertEquals(SearchChoice("비슷한 곳 보기", "SIMILAR_TYPES"), Reply(raw).choices(emptyList()).single())
    }

    @Test
    fun textRemovesMarkupAndRepeatedSentencesInReasonIntroductionQuoteOrder() {
        fun reason(text: String, vararg quotes: String) = NoteLine("REASON", text, quotes.map(::Citation))
        val marked = placeTexts(
            """첫 줄이다.<br />둘째 줄이다. <img src=x onerror="alert(1)">""",
            listOf(reason("북촌은 <strong>침묵관광</strong>을 부탁해요.", "<b>다른</b> 문장이에요."))
        )
        assertEquals("첫 줄이다. 둘째 줄이다.", marked.introduction)
        assertEquals("북촌은 침묵관광을 부탁해요.", marked.lines.single().text)
        assertEquals("다른 문장이에요.", marked.lines.single().citations.single().quote)
        assertEquals("3 < 5 이고 7 > 2", plainText("3 < 5 이고 7 > 2"))
        val texts = placeTexts("숲이 우거진 조용한 길이다. 연못이 있다.", listOf(
            reason("숲이 우거진 조용한 길이에요.", "숲이 우거진 조용한 길이다.", "벤치가 많아 쉬기 좋았다.")
        ))
        assertEquals("연못이 있다.", texts.introduction)
        assertEquals("벤치가 많아 쉬기 좋았다.", texts.lines.single().citations.single().quote)
        val quoted = placeTexts("숲길이 조용하다. 연못이 있다.", listOf(
            reason("숲이 있어 조용해요.", "숲길이 조용하다."),
            reason("장소 설명에 이렇게 나와 있어요: “연못이 있다.”", "연못이 있다.")
        ))
        assertEquals("", quoted.introduction)
        assertEquals(listOf(1, 0), quoted.lines.map { it.citations.size })
        assertEquals(PlaceTexts("", emptyList()), placeTexts(null, emptyList()))
        assertFalse(sameSentence("연못이 있다.", "연못이 있고 숲이 우거진 조용한 길이 이어진다."))
    }

    @Test
    fun historyIsLimitedToLastTwentyAndPrefersSpokenText() {
        val history = ConversationState(
            messages = List(24) { Bubble(Role.USER, "화면 $it", "말 $it") } + Bubble(Role.ASSISTANT, "답", "")
        ).history()
        assertEquals(20, history.size)
        assertEquals("말 5", history.first().content)
        assertEquals("답", history.last().content)
    }
}
