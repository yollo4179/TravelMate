package com.ssafy.travelmate.conversation

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.UUID
import java.util.TimeZone
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationFlowTest {
    private val server = MockWebServer()
    private val position = FakePosition()
    private val recognizer = FakeSpeechToText()
    private val player = FakeTextToSpeechPlayer()
    private val gson = GsonBuilder().serializeNulls().create()
    private lateinit var repository: ConversationRepository
    private lateinit var viewModel: ConversationViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server.start()
        val retrofit = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
        repository = ConversationRepository(retrofit, testCatalog)
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.cancel()
        server.shutdown()
        Dispatchers.resetMain()
    }

    @Test
    fun optionsUseServerBoundsAndRegionAvailability() = runBlocking {
        start()
        val options = requireNotNull(viewModel.state.value.options)
        assertEquals(RadiusBounds(800, 6500), options.radius)
        assertEquals(listOf("종로", "중"), options.areas.first().cities)
        assertFalse(options.areas.last().available)
        assertFalse(viewModel.state.value.filters.useArea)
        assertEquals(0, position.permissionChecks)
    }

    @Test
    fun invalidOptionsDisableRangeAndShowWebError() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"intents":["AUTO"]}"""))
        viewModel = ConversationViewModel(repository, position, recognizer, player)
        val state = await { it.optionsError.isNotEmpty() }
        assertEquals(OPTIONS_ERROR, state.optionsError)
        assertNull(state.options)
        assertFalse(state.filters.useArea)
    }

    @Test
    fun openingSettingsRetriesMissingOptionsOnlyOnceWhileLoading() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        viewModel = ConversationViewModel(repository, position, recognizer, player)
        await { it.optionsError == OPTIONS_ERROR }
        nextRequest()
        viewModel.openSettings(true)
        assertEquals("/api/v1/conversation/options", nextRequest().path)
        viewModel.openSettings(false)
        viewModel.openSettings(true)
        server.enqueue(optionsResponse())
        val state = await { it.options != null }
        assertEquals("", state.optionsError)
        assertEquals(RadiusBounds(800, 6500), state.options?.radius)
        viewModel.openSettings(false)
        viewModel.openSettings(true)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun sendsExactBodyAndNewKeyForEachTurnWithOneConversationId() = runBlocking {
        start()
        val first = answer("첫 답변", ReplyType.PLACES)
        val resultId = UUID.randomUUID().toString()
        first.addProperty("primaryResultId", resultId)
        first.add("items", JsonParser.parseString("""[{"placeId":11,"name":"정원"},{"placeId":7,"name":"궁"}]"""))
        first.add("partlyConfirmed", json("""{"items":[{"placeId":3,"name":"공원"}]}"""))
        server.enqueue(stream(first))
        send("  어디 갈까?  ")
        val original = nextRequest()
        assertEquals("POST", original.method)
        assertEquals("/api/v1/conversation/turns/stream", original.path)
        assertEquals("text/event-stream", original.getHeader("Accept"))
        val firstBody = body(original)
        assertEquals(
            json("""{"message":"어디 갈까?","history":[],"intentHint":"AUTO","planningRequest":null,
                "displayedResult":null,"location":null,"searchContext":{"region":null,"city":null,"category":null,
                "excludePlaceIds":[],"area":null,"themes":[]}}"""),
            firstBody
        )
        viewModel.select(viewModel.state.value.reply!!.places.first())
        viewModel.setIntent(Intent.RECOMMENDATION)
        viewModel.setFilters(SearchFilters(region = "서울", themes = "산책, 정원", useArea = true))
        val preview = frame("RESULT", """{"type":"PLACES","data":[{"placeId":88,"name":"다른 장소"}]}""")
        server.enqueue(sse(preview + frame("COMPLETE", answer("두 번째").toString())))
        send("여기에서")
        assertEquals(DisplayedResult(resultId, listOf(11L, 7L, 3L)), viewModel.state.value.displayed)
        val next = nextRequest()
        val conversationId = original.getHeader("X-Conversation-Id")
        UUID.fromString(conversationId)
        assertEquals(conversationId, next.getHeader("X-Conversation-Id"))
        val firstKey = UUID.fromString(original.getHeader("Idempotency-Key"))
        val secondKey = UUID.fromString(next.getHeader("Idempotency-Key"))
        assertNotEquals(firstKey, secondKey)
        val second = body(next)
        assertEquals("RECOMMENDATION", second.string("intentHint"))
        assertEquals(json("""{"resultId":"$resultId","placeIds":[11,7,3]}"""), second.objectAt("displayedResult"))
        assertEquals(
            json("""{"current":null,"selectedPlaceId":11,"kakaoPlaceId":null,"radiusMeters":null,"previous":null}"""),
            second.objectAt("location")
        )
        assertEquals(listOf("어디 갈까?", "첫 답변"), second.arrayAt("history")!!.map { it.asJsonObject.string("content") })
        assertEquals("CIRCLE", second.objectAt("searchContext")!!.objectAt("area")!!.string("type"))
        viewModel.select(null)
        assertNull(viewModel.state.value.selected)
    }

    @Test
    fun byteChunksAndCrlfShowProgressCardsAndPartialAnswerBeforeCompletion() = runBlocking {
        val frames = frame("STATUS", "\"SEARCHING\"") +
            frame("RESULT", """{"type":"PLACES","data":[{"placeId":7,"name":"정원"}]}""") +
            frame("ANSWER_DELTA", gson.toJson("""{"message":"안녕""")) +
            frame("ANSWER_DELTA", gson.toJson("하세요\"}")) +
            frame("COMPLETE", answer("안녕하세요").toString())
        server.enqueue(sse(frames.replace("\n", "\r\n")).setChunkedBody(frames.replace("\n", "\r\n"), 1))
        val phases = mutableListOf<Phase>()
        val results = mutableListOf<JsonObject>()
        val messages = mutableListOf<String>()
        val reply = repository.turn(
            conversationId = UUID.randomUUID().toString(),
            turn = basicTurn(),
            onPhase = { phases.add(it) },
            onResult = { results.add(it) },
            onMessage = { messages.add(it) }
        )
        assertEquals(listOf(Phase.SEARCHING), phases)
        assertEquals("정원", results.single().arrayAt("data")!!.single().asJsonObject.string("name"))
        assertEquals(listOf("안녕", "안녕하세요"), messages)
        assertEquals("안녕하세요", reply.message)
    }

    @Test
    fun interruptedAndRejectedStreamsRestoreInputWithoutResending() = runBlocking {
        start()
        val failures = listOf(
            sse(frame("ANSWER_DELTA", gson.toJson("""{"message":"안녕"""))),
            sse(frame("ERROR", "{}")),
            sse(frame("UNKNOWN", "{}")),
            MockResponse().setResponseCode(503).setBody("""{"message":"잠시 후 다시 시도해 주세요."}"""),
            MockResponse().setBody("html"),
            stream(answer().apply { addProperty("emotion", "UNKNOWN") })
        )
        failures.forEachIndexed { index, response ->
            server.enqueue(response)
            val text = "다시 보낼 질문 $index"
            val state = send(text)
            assertTrue(state.messages.isEmpty())
            assertEquals(text, state.draft)
            assertTrue(state.live.isEmpty())
            assertTrue(state.error.isNotEmpty())
            assertEquals(index + 2, server.requestCount)
        }
    }

    @Test
    fun noConnectionRetryEvenWhenServerDisconnectsAfterReceivingPost() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(stream(answer()))
        val failure = runCatching {
            repository.turn(UUID.randomUUID().toString(), basicTurn(), {}, {}, {})
        }
        assertTrue(failure.isFailure)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun cancellationStopsAnOpenStreamAndRestoresDraft() = runBlocking {
        start()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        viewModel.setDraft("취소할 질문")
        viewModel.send()
        nextRequest()
        viewModel.toggleExpanded("message_0_quotes")
        viewModel.cancel()
        val state = await { !it.busy }
        assertEquals("취소할 질문", state.draft)
        assertTrue(state.messages.isEmpty())
        assertTrue("message_0_quotes" in state.expanded)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun failedTurnRestoresOnlyTurnStateAndKeepsSelectionAndExpansion() = runBlocking {
        start()
        val initial = answer("먼저 고른 장소", ReplyType.PLACES).apply {
            addProperty("primaryResultId", UUID.randomUUID().toString())
            getAsJsonArray("items").add(json("""{"placeId":7,"name":"정원"}"""))
        }
        server.enqueue(stream(initial))
        val before = send("첫 질문")
        nextRequest()
        viewModel.setDraft("다음 질문")
        viewModel.send()
        nextRequest()
        val selected = before.reply!!.places.single()
        viewModel.select(selected)
        viewModel.toggleExpanded("place_7_intro")
        server.enqueue(sse(frame("ERROR", "{}")))
        val state = await { !it.busy }
        assertEquals(before.messages, state.messages)
        assertEquals("다음 질문", state.draft)
        assertSame(before.reply, state.reply)
        assertEquals(before.displayed, state.displayed)
        assertEquals(before.searchedLocation, state.searchedLocation)
        assertEquals(selected, state.selected)
        assertTrue("place_7_intro" in state.expanded)
        assertEquals(STREAM_FAILURE, state.error)
    }

    @Test
    fun fallbackNoticeAppearsOnlyForConversationReply() = runBlocking {
        start()
        val fallback = answer().apply { addProperty("messageSource", "SERVER_FALLBACK") }
        server.enqueue(stream(fallback))
        assertEquals("서버 대체 응답입니다. 모델 설명은 생성되지 않았습니다.", send("첫 질문").error)
        server.enqueue(jobStream(UUID.randomUUID().toString()))
        server.enqueue(success(fallback))
        assertEquals("", send("추천해줘").error)
    }

    @Test
    fun recommendationPollsInOrderAndMaintainsDisplayedPlaces() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        start()
        val jobId = UUID.randomUUID().toString()
        val confirmed = answer("확인했어", ReplyType.PLACES)
        confirmed.addProperty("messageSource", "SERVER_FALLBACK")
        confirmed.getAsJsonArray("items").add(json("""{"placeId":47,"name":"궁"}"""))
        val completed = confirmed.deepCopy().apply {
            addProperty("message", "확인했어. 다른 곳도 있어.")
            add("partlyConfirmed", json("""{"items":[{"placeId":21,"name":"정원"}]}"""))
        }
        server.enqueue(jobStream(jobId))
        server.enqueue(cardPreview())
        server.enqueue(MockResponse().setBody("""{"status":"RUNNING","preview":{"answer":$confirmed}}"""))
        server.enqueue(MockResponse().setBody("""{"status":"SUCCEEDED","result":$completed}"""))
        viewModel.setDraft("추천해줘")
        viewModel.send()
        val cards = await { it.reply?.places?.isNotEmpty() == true }
        assertEquals(listOf(47L), cards.displayed?.placeIds)
        assertTrue(cards.busy)
        val ready = await { it.messages.lastOrNull()?.text == "확인했어" }
        assertTrue(ready.busy)
        assertEquals("", ready.error)
        val finished = await { !it.busy }
        assertEquals(listOf(47L, 21L), finished.displayed?.placeIds)
        assertEquals("확인했어. 다른 곳도 있어.", finished.messages.last().text)
        assertEquals(3, finished.messages.size)
        assertEquals("", finished.error)
        nextRequest()
        repeat(3) {
            val poll = nextRequest()
            assertEquals("GET", poll.method)
            assertEquals("/api/v1/recommendation-jobs/$jobId", poll.path)
        }
    }

    @Test
    fun confirmedCardsStayVisibleWhenJobFailsOrHttpRequestFails() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        start()
        val failures = listOf(
            MockResponse().setBody("""{"status":"FAILED","errorMessage":"실패"}"""),
            MockResponse().setResponseCode(503)
        )
        failures.forEach { failure ->
            val jobId = UUID.randomUUID().toString()
            val confirmed = answer("확인된 추천", ReplyType.PLACES)
            confirmed.getAsJsonArray("items").add(json("""{"placeId":47,"name":"궁"}"""))
            server.enqueue(jobStream(jobId))
            server.enqueue(MockResponse().setBody("""{"status":"RUNNING","preview":{"answer":$confirmed}}"""))
            server.enqueue(failure)
            val state = send("추천해줘")
            assertEquals("확인된 추천", state.messages.last().text)
            assertEquals(listOf(47L), state.displayed?.placeIds)
            assertEquals(jobId, state.displayed?.resultId)
            assertEquals("", state.error)
            assertEquals("", state.draft)
        }
    }

    @Test
    fun failedJobWithoutConfirmedAnswerKeepsTurnCardsAndDraft() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        start()
        val jobId = UUID.randomUUID().toString()
        server.enqueue(jobStream(jobId))
        server.enqueue(cardPreview())
        server.enqueue(MockResponse().setBody("""{"status":"FAILED","errorMessage":"추천 실패"}"""))
        val state = send("추천해줘")
        assertEquals("추천 실패", state.error)
        assertEquals("추천해줘", state.draft)
        assertEquals(listOf("추천해줘", "찾아볼게"), state.messages.map { it.text })
        assertEquals(DisplayedResult(jobId, listOf(47L)), state.displayed)
        assertEquals("궁", state.reply?.places?.single()?.name)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun timedOutJobWithoutConfirmedAnswerKeepsTurnCardsAndDraft() = runBlocking {
        val scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
        start()
        val jobId = UUID.randomUUID().toString()
        server.enqueue(jobStream(jobId))
        server.enqueue(cardPreview())
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        viewModel.setDraft("추천해줘")
        viewModel.send()
        await { it.displayed?.resultId == jobId }
        scheduler.advanceTimeBy(180_000)
        scheduler.runCurrent()
        val state = await { !it.busy }
        assertEquals("추천 결과가 늦어지고 있어요. 잠시 후 다시 물어봐 줘.", state.error)
        assertEquals("추천해줘", state.draft)
        assertEquals(listOf("추천해줘", "찾아볼게"), state.messages.map { it.text })
        assertEquals(DisplayedResult(jobId, listOf(47L)), state.displayed)
        assertEquals("궁", state.reply?.places?.single()?.name)
    }

    @Test
    fun locationTimesOutAfterTenSecondsWithoutAnotherRequest() = runBlocking {
        val scheduler = TestCoroutineScheduler()
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
        start()
        position.granted = true
        position.waitForFix = true
        enqueueNeedLocation(UUID.randomUUID().toString())
        viewModel.setDraft("내 근처")
        viewModel.send()
        withTimeout(5000) { position.started.await() }
        scheduler.advanceTimeBy(9999)
        assertTrue(viewModel.state.value.busy)
        scheduler.advanceTimeBy(1)
        scheduler.runCurrent()
        val state = await { !it.busy }
        assertEquals(UNAVAILABLE, state.messages.last().text)
        assertEquals("내 근처", state.draft)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun permissionIsRequestedOnlyOnNeedLocationAndRepeatsQuestionWithCurrentPosition() = runBlocking {
        start()
        val jobId = UUID.randomUUID().toString()
        enqueueNeedLocation(jobId)
        server.enqueue(stream(answer("지금 근처예요")))
        viewModel.setDraft("내 근처")
        viewModel.send()
        await { it.permissionRequested }
        assertEquals(1, position.permissionChecks)
        assertEquals(0, position.reads)
        viewModel.onPermissionResult(true)
        val state = await { !it.busy }
        assertEquals(1, position.reads)
        assertEquals(position.current, state.here)
        assertEquals(listOf("내 근처", "지금 근처예요"), state.messages.map { it.text })
        val first = nextRequest()
        assertTrue(body(first).get("location").isJsonNull)
        nextRequest()
        val retry = nextRequest()
        assertEquals(first.path, retry.path)
        assertNotEquals(first.getHeader("Idempotency-Key"), retry.getHeader("Idempotency-Key"))
        val repeated = body(retry)
        assertEquals("내 근처", repeated.string("message"))
        assertEquals(0, repeated.arrayAt("history")!!.size())
        val location = repeated.objectAt("location")!!
        assertEquals(gson.toJsonTree(position.current), location.get("current"))
        assertEquals(json("""{"jobId":"$jobId","use":"REPEAT"}"""), location.objectAt("previous"))
        assertTrue(repeated.objectAt("searchContext")!!.get("area").isJsonNull)
        repeat(2) { server.enqueue(MockResponse().setBody("""{"status":"UNKNOWN"}""")) }
        viewModel.showRoute(Place(11, "정원", latitude = 37.58, longitude = 126.99))
        val routed = await { it.route?.summary?.contains("경로 없음") == true }
        assertFalse(routed.settingsOpen)
        assertEquals(11L, routed.mapPlaceId)
        repeat(2) {
            val url = nextRequest().requestUrl!!
            assertEquals(state.filters.center.latitude.toString(), url.queryParameter("originLatitude"))
            assertEquals(state.filters.center.longitude.toString(), url.queryParameter("originLongitude"))
        }
    }

    @Test
    fun permissionDenialAndUnavailablePositionReturnGuidanceAndDraft() = runBlocking {
        start()
        enqueueNeedLocation(UUID.randomUUID().toString())
        viewModel.setDraft("근처에 갈 곳")
        viewModel.send()
        await { it.permissionRequested }
        viewModel.onPermissionResult(false)
        val denied = await { !it.busy }
        assertEquals(DENIED, denied.messages.last().text)
        assertEquals("근처에 갈 곳", denied.draft)
        assertEquals(0, position.reads)
        assertEquals(3, server.requestCount)
        position.granted = true
        position.current = null
        enqueueNeedLocation(UUID.randomUUID().toString())
        val unavailable = send("내 주변")
        assertEquals(UNAVAILABLE, unavailable.messages.last().text)
        assertEquals("내 주변", unavailable.draft)
        assertEquals(1, position.reads)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun nextSearchSendsTheExactUseWithThePreviousJob() = runBlocking {
        start()
        val jobId = UUID.randomUUID().toString()
        val result = answer("다른 조건도 볼까요?", ReplyType.PLACES).apply {
            add("nextSearches", JsonParser.parseString("""[{"label":"비슷한 곳 보기","use":"SIMILAR_TYPES"}]"""))
        }
        server.enqueue(jobStream(jobId))
        server.enqueue(success(result))
        val choice = send("물가").choices.single()
        nextRequest()
        nextRequest()
        server.enqueue(stream(answer()))
        viewModel.choose(choice)
        await { !it.busy }
        val previous = body(nextRequest()).objectAt("location")!!.objectAt("previous")!!
        assertEquals("SIMILAR_TYPES", previous.string("use"))
        assertEquals(jobId, previous.string("jobId"))
    }

    @Test
    fun unfamiliarUseAndKakaoSpokenNameSurviveFollowUpAndWholeRegionClearsLimits() = runBlocking {
        start()
        val jobId = UUID.randomUUID().toString()
        val options = answer("어디로 갈까?", ReplyType.PLACES).apply {
            add("nextSearches", JsonParser.parseString("""[
                {"label":"새 조건","use":"FUTURE_USE","future":true},
                {"label":"서울 전체","use":"WHOLE_REGION"}]"""))
            add("location", json("""{"kakaoAnchor":{"name":"시험카페"},
                "choices":[{"name":"시험카페 가나점","city":"중","kakaoPlaceId":"91"}]}"""))
        }
        server.enqueue(jobStream(jobId))
        server.enqueue(success(options))
        viewModel.setFilters(SearchFilters(region = "서울", useArea = true))
        viewModel.setFilters(viewModel.state.value.filters.copy(city = "중"))
        val initial = send("카페")
        nextRequest()
        nextRequest()
        assertTrue(initial.reply!!.raw.objectAt("futureField")!!.has("version"))
        server.enqueue(stream(options))
        viewModel.choose(initial.choices.first { it.use == "FUTURE_USE" })
        val future = await { !it.busy }
        val request = body(nextRequest())
        assertEquals("카페", request.string("message"))
        assertEquals(json("""{"jobId":"$jobId","use":"FUTURE_USE"}"""), request.objectAt("location")!!.objectAt("previous"))
        server.enqueue(stream(options))
        viewModel.choose(future.choices.first { it.location.kakaoPlaceId != null })
        val kakao = await { !it.busy }
        assertEquals("시험카페", kakao.messages[kakao.messages.lastIndex - 1].spoken)
        assertEquals("91", body(nextRequest()).objectAt("location")!!.string("kakaoPlaceId"))
        server.enqueue(stream(answer()))
        viewModel.choose(kakao.choices.first { it.use == "WHOLE_REGION" })
        val widened = await { !it.busy }
        assertEquals("", widened.filters.city)
        assertFalse(widened.filters.useArea)
        val context = body(nextRequest()).objectAt("searchContext")!!
        assertTrue(context.get("area").isJsonNull && context.get("city").isJsonNull)
        assertEquals("서울", context.string("region"))
    }

    @Test
    fun unconfirmedCandidatesAreLocalAndBodyConditionStartsAnotherTurn() = runBlocking {
        start()
        val jobId = UUID.randomUUID().toString()
        val result = answer(type = ReplyType.PLACES).apply {
            add("unconfirmed", json("""{"items":[{"placeId":7,"name":"공원"}],
                "placeNotes":[],"line":{"text":"여기도 있어.","emotion":"GUIDING"}}"""))
            add("partlyConfirmed", json("""{"items":[{"placeId":7,"name":"공원"}]}"""))
            add("accessGuide", json("""{"label":"안내","url":"https://example.org","canIgnoreBodyCondition":true}"""))
        }
        server.enqueue(jobStream(jobId))
        server.enqueue(success(result))
        send("몸 상태")
        nextRequest()
        nextRequest()
        viewModel.showUnconfirmed()
        val local = viewModel.state.value
        assertEquals(3, server.requestCount)
        assertNull(local.reply?.partlyConfirmed)
        assertNull(local.reply?.unconfirmed)
        assertEquals(listOf(7L), local.displayed?.placeIds)
        assertEquals("여기도 있어.", local.messages.last().text)
        server.enqueue(stream(answer()))
        viewModel.searchWithoutBodyCondition()
        await { !it.busy }
        val body = body(nextRequest())
        assertEquals(WITHOUT_BODY, body.string("message"))
        assertEquals("WITHOUT_BODY_CONDITION", body.objectAt("location")!!.objectAt("previous")!!.string("use"))
    }

    @Test
    fun planningRequestNeedsBothTimesAndRangeAndConvertsDeviceTimeToUtc() = runBlocking {
        start()
        val times = PlanningTimes("2027-01-15T00:30", "2027-01-15T02:00")
        listOf(PlanningTimes(), times.copy(startAt = ""), times.copy(endAt = "")).forEach { incomplete ->
            viewModel.setTimes(incomplete)
            server.enqueue(stream(answer()))
            send("일정 만들기")
            assertTrue(body(nextRequest()).get("planningRequest").isJsonNull)
        }
        viewModel.setTimes(times)
        val requestCount = server.requestCount
        val missingArea = send("일정 만들기")
        assertEquals("일정 생성을 위해 기준 핀과 반경을 설정해 주세요.", missingArea.error)
        assertEquals("일정 만들기", missingArea.draft)
        assertEquals(requestCount, server.requestCount)

        viewModel.setFilters(SearchFilters(useArea = true, themes = "궁궐, 산책", radius = 1800))
        viewModel.movePin(Position(37.58, 126.99))
        viewModel.setTimes(times.copy(endAt = times.startAt))
        assertEquals("일정 시작·종료 시간을 확인해 주세요.", send("일정 만들기").error)
        assertEquals(requestCount, server.requestCount)
        viewModel.setTimes(times)
        val originalZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"))
            server.enqueue(stream(answer()))
            send("일정 만들기")
            val plan = body(nextRequest()).objectAt("planningRequest")
            assertEquals(
                json("""{
                    "inputMethod":"TEXT","requiredStops":[],
                    "context":{
                        "area":{"type":"CIRCLE","center":{"lat":37.58,"lon":126.99},"radiusMeters":1800,"regionId":null},
                        "origin":{"coordinate":{"lat":37.58,"lon":126.99},"label":"선택한 기준 핀","source":"SELECTED_POINT"},
                        "destination":null,"startAt":"2027-01-14T15:30:00.000Z","endAt":"2027-01-14T17:00:00.000Z",
                        "transportMode":"WALK","objective":"DURATION",
                        "preferences":{"themes":["궁궐","산책"],"avoid":[],"pace":"RELAXED","partySize":1,"budgetKrw":null},
                        "categoryRequirements":[],"additionalRequest":null,"unknownHoursPolicy":"ALLOW_WITH_WARNING"
                    }
                }"""),
                plan
            )
        } finally {
            TimeZone.setDefault(originalZone)
        }
        viewModel.setTimes(PlanningTimes())
        server.enqueue(stream(answer()))
        send("다시 물어보기")
        assertTrue(body(nextRequest()).get("planningRequest").isJsonNull)
    }

    @Test
    fun unfamiliarPlanningJobStatusIsShownVerbatim() = runBlocking {
        start()
        val job = answer("일정을 만들고 있어요.", ReplyType.PLANNING_JOB).apply {
            addProperty("intent", "PLAN")
            add("data", json("""{"jobId":"${UUID.randomUUID()}","status":"WAITING_FOR_REVIEW"}"""))
        }
        server.enqueue(stream(job))
        val reply = requireNotNull(send("일정을 짜 줘").reply)
        assertEquals("WAITING_FOR_REVIEW", reply.jobStatusText)
        assertNull(reply.jobStatus)
    }

    @Test
    fun checkingPlanningJobSendsPlanIntentAndDisplaysOrderedDraft() = runBlocking {
        start()
        val jobId = UUID.randomUUID().toString()
        val job = answer("일정을 만들고 있어요.", ReplyType.PLANNING_JOB).apply {
            addProperty("intent", "PLAN")
            add("data", json("""{"jobId":"$jobId","status":"RUNNING"}"""))
        }
        server.enqueue(stream(job))
        val pending = send("일정을 짜 줘")
        assertEquals(jobId, pending.reply?.jobId)
        assertEquals(JobStatus.RUNNING, pending.reply?.jobStatus)
        nextRequest()
        val draft = answer("초안을 만들었어요.", ReplyType.DRAFT).apply {
            addProperty("intent", "PLAN")
            getAsJsonArray("items").add(json("""{
                "planId":42,"title":"궁궐 산책",
                "pins":[
                    {"placeId":22,"sequence":2,"name":"정원","stayMinutes":30,"explanation":"산책하기 좋아요."},
                    {"placeId":11,"sequence":1,"name":"궁","stayMinutes":60,"explanation":null}
                ],
                "warnings":["운영시간을 확인하세요."]
            }"""))
        }
        server.enqueue(stream(draft))
        viewModel.checkPlanningJob()
        val completed = await { !it.busy }
        val sent = body(nextRequest())
        assertEquals("PLAN", sent.string("intentHint"))
        assertEquals("작업 ${jobId}의 현재 상태와 완성된 초안을 확인해줘.", sent.string("message"))
        assertEquals(
            DraftSummary(
                title = "궁궐 산책",
                stops = listOf(DraftStop(1, "궁", 60, null), DraftStop(2, "정원", 30, "산책하기 좋아요.")),
                warnings = listOf("운영시간을 확인하세요.")
            ),
            completed.reply?.drafts?.single()
        )
    }

    private fun optionsResponse() = MockResponse().setBody("""{"intents":["AUTO","PLAN","CONVERSATION","RECOMMENDATION"],
            "radiusMeters":{"min":800,"max":6500},"catalog":{"areas":[
            {"region":"서울","available":true,"cities":["종로","중"]},{"region":"부산","available":false,"cities":[]}]}}""")

    @Test
    fun recognitionAppendsOnlyFinalTextWithoutSendingAndRespectsDraftLimit() = runBlocking {
        start()
        viewModel.setDraft("서울에서  ")
        assertTrue(viewModel.microphonePressed(granted = false))
        viewModel.microphonePermissionResult(granted = true, canAskAgain = false)
        recognizer.emit(RecognitionEvent.Partial("산책"))
        assertEquals("산책", viewModel.voiceState.value.partial)
        assertEquals("서울에서  ", viewModel.state.value.draft)
        recognizer.emit(RecognitionEvent.Final("산책할 곳"))
        assertEquals("서울에서 산책할 곳", viewModel.state.value.draft)
        assertEquals(MicrophoneState.IDLE, viewModel.voiceState.value.microphone)
        val prefix = "가".repeat(MAX_DRAFT_LENGTH - 3)
        viewModel.setDraft(prefix)
        viewModel.microphonePressed(granted = true)
        recognizer.emit(RecognitionEvent.Final("공원 추천"))
        assertEquals("$prefix 공원", viewModel.state.value.draft)
        assertTrue(viewModel.state.value.messages.isEmpty())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun onlyValidatedDialogueIsReadAndReturningDoesNotReplayIt() = runBlocking {
        start()
        server.enqueue(stream(answer("지난 대화")))
        send("첫 질문")
        viewModel.toggleReading()
        player.emit(PlayerEvent.READY)
        assertTrue(player.spoken.isEmpty())
        val reply = answer("원문", ReplyType.PLACES).apply {
            add("dialogue", JsonParser.parseString(
                """[{"text":"찾았어!","emotion":"HAPPY"},{"text":"여기야.","emotion":"GUIDING"}]"""
            ))
            add("items", JsonParser.parseString("""[{"placeId":1,"name":"정원"}]"""))
            add("placeNotes", JsonParser.parseString(
                """[{"placeId":1,"lines":[{"kind":"REASON","text":"판단 근거","citations":[]}]}]"""
            ))
        }
        val delta = frame("ANSWER_DELTA", gson.toJson("""{"message":"작성 중"}"""))
        val partial = frame("STATUS", "\"SEARCHING\"") + delta
        server.enqueue(
            sse(partial + frame("COMPLETE", reply.toString()))
                .throttleBody(partial.toByteArray().size.toLong(), 200, TimeUnit.MILLISECONDS)
        )
        viewModel.setDraft("다음 질문")
        viewModel.send()
        await { it.live == "작성 중" }
        assertTrue(player.spoken.isEmpty())
        await { !it.busy }
        val expected = listOf("찾았어!", "여기야.")
        assertEquals(expected, player.spoken)
        viewModel.onVoiceScreenHidden()
        viewModel.onVoiceScreenVisible()
        player.emit(PlayerEvent.READY)
        assertEquals(expected, player.spoken)
        server.enqueue(sse(delta + frame("COMPLETE", answer().apply {
            addProperty("emotion", "UNKNOWN")
        }.toString())))
        assertTrue(send("잘못된 응답").error.isNotEmpty())
        assertEquals(expected, player.spoken)
    }

    @Test
    fun sendingAnotherQuestionStopsPlaybackBeforeNewAnswer() = runBlocking {
        start()
        viewModel.toggleReading()
        player.emit(PlayerEvent.READY)
        server.enqueue(stream(answer("첫 답")))
        send("첫 질문")
        assertEquals(ReadingState.PLAYING, viewModel.voiceState.value.reading)
        server.enqueue(stream(answer("다음 답")))
        send("다음 질문")
        assertEquals(1, player.stopCount)
        assertEquals(listOf("첫 답", "다음 답"), player.spoken)
    }

    @Test
    fun stoppingReadingLeavesJobRunningAndBusyBlocksMicrophone() = runBlocking {
        start()
        viewModel.toggleReading()
        player.emit(PlayerEvent.READY)
        server.enqueue(jobStream(UUID.randomUUID().toString()))
        viewModel.setDraft("추천")
        viewModel.send()
        nextRequest()
        nextRequest()
        assertEquals(listOf("찾아볼게"), player.spoken)
        assertFalse(viewModel.microphonePressed(granted = false))
        assertFalse(viewModel.microphonePressed(granted = true))
        assertTrue(recognizer.callbacks.isEmpty())
        viewModel.toggleReading()
        assertEquals(1, player.stopCount)
        assertTrue(viewModel.state.value.busy)
        server.enqueue(success(answer("완료")))
        assertEquals("완료", await { !it.busy }.messages.last().text)
        assertEquals(listOf("찾아볼게"), player.spoken)
    }

    @Test
    fun completionReadsOnlyChangedLastLineAfterConfirmedAnswer() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        start()
        viewModel.toggleReading()
        player.emit(PlayerEvent.READY)
        val confirmed = answer("확인했어", ReplyType.PLACES)
        confirmed.getAsJsonArray("items").add(json("""{"placeId":47,"name":"궁"}"""))
        val expected = mutableListOf<String>()
        for (lastLine in listOf("확인했어", "다른 곳도 있어.")) {
            val completed = confirmed.deepCopy().apply { addProperty("message", lastLine) }
            server.enqueue(jobStream(UUID.randomUUID().toString()))
            server.enqueue(MockResponse().setBody("""{"status":"RUNNING","preview":{"answer":$confirmed}}"""))
            server.enqueue(success(completed))
            assertEquals(lastLine, send("추천해 줘").messages.last().text)
            expected.addAll(listOf("찾아볼게", "확인했어"))
            if (lastLine != "확인했어") expected.add(lastLine)
            assertEquals(expected, player.spoken)
        }
    }

    private suspend fun start() {
        server.enqueue(optionsResponse())
        viewModel = ConversationViewModel(repository, position, recognizer, player)
        viewModel.onVoiceScreenVisible()
        await { it.options != null }
        assertEquals("/api/v1/conversation/options", nextRequest().path)
    }

    private suspend fun send(message: String): ConversationState {
        viewModel.setDraft(message)
        viewModel.send()
        return await { !it.busy }
    }

    private suspend fun await(predicate: (ConversationState) -> Boolean) =
        withTimeout(5000) { viewModel.state.first { predicate(it) } }

    private fun enqueueNeedLocation(jobId: String) {
        server.enqueue(jobStream(jobId))
        server.enqueue(success(answer("위치를 알려줄래?").apply {
            add("location", json("""{"status":"NEED_LOCATION"}"""))
        }))
    }

    private fun jobStream(jobId: String) = stream(answer("찾아볼게", ReplyType.RECOMMENDATION_JOB).apply {
        add("data", json("""{"jobId":"$jobId"}"""))
    })

    private fun success(result: JsonObject) = MockResponse().setBody("""{"status":"SUCCEEDED","result":$result}""")
    private fun cardPreview() = MockResponse().setBody(
        """{"status":"RUNNING","preview":{"type":"PLACES","items":[{"placeId":47,"name":"궁"}]}}"""
    )
    private fun stream(reply: JsonObject) = sse(frame("COMPLETE", reply.toString()))
    private fun sse(text: String) = MockResponse().setHeader("Content-Type", "text/event-stream; charset=utf-8").setBody(text)
    private fun frame(event: String, payload: String) = "event: $event\ndata: $payload\n\n"
    private fun nextRequest() = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
    private fun body(request: RecordedRequest) = json(request.body.readUtf8())

    private fun basicTurn() = Turn(
        message = "안녕",
        history = emptyList(),
        searchContext = SearchFilters().context(null),
        intentHint = Intent.AUTO,
        planningRequest = null,
        displayedResult = null,
        location = null
    )

    private class FakePosition : PositionSource {
        var permissionChecks = 0
        var reads = 0
        var granted = false
        var waitForFix = false
        val started = CompletableDeferred<Unit>()
        var current: Position? = Position(37.56, 126.98)
        override fun hasPermission(): Boolean {
            permissionChecks++
            return granted
        }

        override suspend fun locate(): Position? {
            reads++
            started.complete(Unit)
            if (waitForFix) awaitCancellation()
            return current
        }
    }
}
