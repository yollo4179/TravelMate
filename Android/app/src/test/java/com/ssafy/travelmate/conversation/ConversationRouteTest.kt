package com.ssafy.travelmate.conversation

import com.ssafy.travelmate.data.remote.dto.requests.plan.Coordinate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationRouteTest {
    private val server = MockWebServer()
    private val origin = Position(37.56, 126.98)
    private val place = Place(7, "궁", latitude = 37.58, longitude = 126.99)
    private val destination = requireNotNull(place.position())
    private lateinit var repository: ConversationRepository
    private lateinit var viewModel: ConversationViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server.start()
        val retrofit = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().retryOnConnectionFailure(false).build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
        repository = ConversationRepository(retrofit, testCatalog)
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    @Test
    fun routeUsesPinAndDestinationAndReadsLongitudeFirstAcrossLegs() = runBlocking {
        val bothStarted = CountDownLatch(2)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                bothStarted.countDown()
                if (!bothStarted.await(2, TimeUnit.SECONDS)) return MockResponse().setResponseCode(504)
                return if (request.requestUrl?.encodedPath == "/api/routes/walkway") walking() else transit()
            }
        }
        val route = repository.routes(origin, destination, place.name)
        assertEquals("궁까지 도보 18분 · 1.3km · 대중교통 9분", route.summary)
        assertEquals(
            listOf(Coordinate(37.56, 126.98), Coordinate(37.57, 126.985), Coordinate(37.58, 126.99)),
            route.path
        )
        val requests = List(2) { nextRequest() }.associateBy { it.requestUrl!!.encodedPath }
        val walk = requests.getValue("/api/routes/walkway").requestUrl!!
        val transport = requests.getValue("/api/routes/transport").requestUrl!!
        assertEquals("BROAD_FIRST", walk.queryParameter("preference"))
        assertNull(transport.queryParameter("preference"))
        listOf(walk, transport).forEach { url ->
            assertEquals(origin.latitude.toString(), url.queryParameter("originLatitude"))
            assertEquals(origin.longitude.toString(), url.queryParameter("originLongitude"))
            assertEquals(destination.latitude.toString(), url.queryParameter("destinationLatitude"))
            assertEquals(destination.longitude.toString(), url.queryParameter("destinationLongitude"))
        }
    }

    @Test
    fun noRouteIsDifferentFromNetworkAuthAndServerFailures() = runBlocking {
        val noWalk = MockResponse().setBody("""{"status":"SAME_POINT","legs":[]}""")
        val noTransit = MockResponse().setBody("""{"status":"NO_RESULTS","routes":[]}""")
        val none = routes(noWalk, noTransit)
        assertEquals("궁까지 도보 경로 없음 (SAME_POINT) · 대중교통 경로 없음 (NO_RESULTS)", none.summary)
        assertTrue(none.path.isEmpty())

        val quota = MockResponse().setResponseCode(429).setBody(
            """{"code":"ERR_ROUTE_002","message":"길찾기 API 사용량을 초과했습니다."}"""
        )
        val walkFailure = routes(quota, transit())
        assertEquals(
            "궁까지 도보 조회 실패: 길찾기 API 사용량을 초과했습니다. (ERR_ROUTE_002) · 대중교통 9분",
            walkFailure.summary
        )
        assertTrue(walkFailure.path.isEmpty())
        val transportFailure = routes(walking(), MockResponse().setResponseCode(502).setBody("<html>"))
        assertEquals("궁까지 도보 18분 · 1.3km · 대중교통 조회 실패: 서버 오류 502", transportFailure.summary)
        assertEquals(3, transportFailure.path.size)
        listOf(401, 403).forEach { status ->
            val denied = routes(MockResponse().setResponseCode(status), transit())
            assertEquals("궁까지 도보 조회 실패: 로그인이 필요해요 · 대중교통 9분", denied.summary)
        }
        val network = routes(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST), transit())
        assertEquals("궁까지 도보 조회 실패: 서버에 연결하지 못했어요 · 대중교통 9분", network.summary)
    }

    @Test
    fun unfamiliarRouteStatusesAreShownVerbatimAsNoRoute() = runBlocking {
        val result = routes(
            MockResponse().setBody("""{"status":"WALK_BLOCKED"}"""),
            MockResponse().setBody("""{"status":"TRANSIT_PAUSED","routes":[]}""")
        )
        assertEquals("궁까지 도보 경로 없음 (WALK_BLOCKED) · 대중교통 경로 없음 (TRANSIT_PAUSED)", result.summary)
        assertTrue(result.path.isEmpty())
    }

    @Test
    fun movingPinClearsRouteWithoutEnablingRangeAndNewRecommendationsClearItToo() = runBlocking {
        start()
        server.dispatcher = routeDispatcher()
        viewModel.showRoute(place)
        await { it.route?.path?.isNotEmpty() == true }
        val moved = Position(37.52, 126.96)
        viewModel.movePin(moved)
        assertEquals(moved, viewModel.state.value.filters.center)
        assertFalse(viewModel.state.value.filters.useArea)
        assertNull(viewModel.state.value.route)
        viewModel.setFilters(viewModel.state.value.filters.copy(useArea = true))
        viewModel.movePin(origin)
        assertTrue(viewModel.state.value.filters.useArea)
        viewModel.showRoute(place)
        await { it.route?.path?.isNotEmpty() == true }
        viewModel.openSettings(false)
        viewModel.setDraft("다른 곳")
        viewModel.send()
        val updated = await { !it.busy }
        assertEquals("다른 정원", updated.reply?.places?.single()?.name)
        assertNull(updated.route)
    }

    @Test
    fun earlierMarkerResponseCannotReplaceLatestRoute() = runBlocking {
        start()
        val waiting = CountDownLatch(2)
        val release = CountDownLatch(1)
        val returned = CountDownLatch(2)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val old = url.queryParameter("destinationLatitude") == destination.latitude.toString()
                if (old) {
                    waiting.countDown()
                    release.await(3, TimeUnit.SECONDS)
                    returned.countDown()
                }
                return if (url.encodedPath == "/api/routes/walkway") walking() else transit()
            }
        }
        try {
            viewModel.showRoute(place)
            assertTrue(waiting.await(2, TimeUnit.SECONDS))
            val next = place.copy(placeId = 8, name = "정원", latitude = 37.6)
            viewModel.showRoute(next)
            val latest = await { it.route?.path?.isNotEmpty() == true }
            assertEquals("정원까지 도보 18분 · 1.3km · 대중교통 9분", latest.route?.summary)
            release.countDown()
            assertTrue(returned.await(2, TimeUnit.SECONDS))
            assertEquals(latest.route, viewModel.state.value.route)
            assertEquals(5, server.requestCount)
        } finally {
            release.countDown()
        }
    }

    private suspend fun start() {
        server.enqueue(
            MockResponse().setBody("""{"intents":["AUTO","PLAN","CONVERSATION","RECOMMENDATION"],
                "radiusMeters":{"min":500,"max":10000},"catalog":{"areas":[]}}""")
        )
        viewModel = ConversationViewModel(repository, object : PositionSource {
            override fun hasPermission() = false
            override suspend fun locate(): Position? = error("현재 위치를 사용하면 안 됩니다.")
        }, FakeSpeechToText(), FakeTextToSpeechPlayer())
        await { it.options != null }
        viewModel.movePin(origin)
    }

    private suspend fun await(predicate: (ConversationState) -> Boolean): ConversationState =
        withTimeout(5000) { viewModel.state.first { predicate(it) } }

    private fun nextRequest() = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))

    private suspend fun routes(walk: MockResponse, transport: MockResponse): RouteDisplay {
        server.dispatcher = routeDispatcher(walk, transport)
        return repository.routes(origin, destination, place.name)
    }

    private fun routeDispatcher(
        walk: MockResponse = walking(),
        transport: MockResponse = transit()
    ) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
            when (request.requestUrl?.encodedPath) {
                "/api/routes/walkway" -> walk
                "/api/routes/transport" -> transport
                "/api/v1/conversation/turns/stream" -> {
                    val reply = answer(type = ReplyType.PLACES)
                    reply.getAsJsonArray("items").add(json("""{"placeId":8,"name":"다른 정원"}"""))
                    MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("event: COMPLETE\ndata: $reply\n\n")
                }
                else -> MockResponse().setResponseCode(404)
            }
    }

    private fun walking() = MockResponse().setBody(
        """{"status":"OK","durationMinutes":18,"distanceMeters":1320,"legs":[
            {"steps":[{"path":[[126.98,37.56]]},{"path":[[126.985,37.57]]}]},
            {"steps":[{"path":[[126.99,37.58]]}]}]}"""
    )

    private fun transit() = MockResponse().setBody(
        """{"status":"OK","routes":[{"durationMinutes":30},{"durationMinutes":9},{"durationMinutes":15}]}"""
    )
}
