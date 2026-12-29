package com.ssafy.travelmate.auth

import com.google.gson.Gson
import com.ssafy.travelmate.apis.AuthApi
import com.ssafy.travelmate.apis.UserApi
import com.ssafy.travelmate.base.AuthInterceptor
import com.ssafy.travelmate.base.AuthStore
import com.ssafy.travelmate.base.SessionExpiry
import com.ssafy.travelmate.base.authHttpLogging
import com.ssafy.travelmate.conversation.ConversationRepository
import com.ssafy.travelmate.conversation.Intent
import com.ssafy.travelmate.conversation.INTERRUPTED
import com.ssafy.travelmate.conversation.Phase
import com.ssafy.travelmate.conversation.SearchFilters
import com.ssafy.travelmate.conversation.Turn
import com.ssafy.travelmate.conversation.answer
import com.ssafy.travelmate.conversation.testCatalog
import com.ssafy.travelmate.data.db.Member
import com.ssafy.travelmate.data.remote.dto.requests.login.SignupRequest
import com.ssafy.travelmate.repositories.AuthRepository
import com.ssafy.travelmate.repositories.DuplicateCheck
import com.ssafy.travelmate.viewmodels.login.SignupViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val NOW_SECONDS = 1_800_000_000L

@OptIn(ExperimentalCoroutinesApi::class)
class AuthFlowTest {
    private val server = MockWebServer()
    private val store = MemoryStore()
    private val expiries = CopyOnWriteArrayList<SessionExpiry>()
    private val logs = CopyOnWriteArrayList<String>()
    private val members = mutableListOf<Member>()
    private val gson = Gson()
    private lateinit var client: OkHttpClient
    private lateinit var retrofit: Retrofit
    private lateinit var repository: AuthRepository

    @Before
    fun setUp() {
        server.start()
        client = OkHttpClient.Builder()
            .readTimeout(1, TimeUnit.SECONDS)
            .addInterceptor(authHttpLogging(true) { logs.add(it) })
            .addInterceptor(
                AuthInterceptor(
                    store = store,
                    refreshUrl = server.url("/api/auth/refresh").toString(),
                    currentTimeSeconds = { NOW_SECONDS },
                    onExpired = { expiries.add(it) }
                )
            )
            .build()
        retrofit = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
        repository = AuthRepository(
            api = retrofit.create(AuthApi::class.java),
            userApi = retrofit.create(UserApi::class.java),
            store = store,
            saveMember = { members.add(it) }
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun socialLoginKeepsBodyTokensAndNewUserTemporaryToken() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"isNewUser":false,"accessToken":"social","refreshToken":"social-refresh"}"""
            )
        )
        assertTrue(repository.login("identity", "GOOGLE").isSuccess)
        assertEquals("social", store.access)
        assertEquals("social-refresh", store.refresh)
        server.enqueue(MockResponse().setBody("""{"isNewUser":true,"tempToken":"temporary"}"""))
        val signup = repository.login("identity", "GOOGLE").getOrThrow()
        assertTrue(signup.isNewUser)
        assertEquals("temporary", signup.tempToken)
        assertEquals("social", store.access)
        repeat(2) { assertNull(nextRequest().getHeader("Authorization")) }
    }

    @Test
    fun localLoginSavesCookieAndProfile() = runBlocking {
        server.enqueue(
            loginResponse()
                .addHeader("Set-Cookie", "other=ignore")
                .addHeader("Set-Cookie", "refreshToken=rotated; Path=/; HttpOnly")
        )
        assertTrue(repository.loginLocal("traveler", "secret").isSuccess)
        assertEquals("local", store.access)
        assertEquals("rotated", store.refresh)
        assertEquals("user-1", store.uid)
        assertEquals(listOf(Member("user-1", "여행자", "user@example.org", "photo")), members)
        assertPost("/api/auth/login", mapOf("userId" to "traveler", "password" to "secret"))
        assertFalse(logs.any { "secret" in it || "rotated" in it })
    }

    @Test
    fun loginRequiresCookieAndDisplaysServerMessage() = runBlocking {
        server.enqueue(loginResponse())
        assertTrue(repository.loginLocal("traveler", "secret").isFailure)
        assertTrue(members.isEmpty())
        assertOriginalTokens()
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"message":"비밀번호가 일치하지 않습니다."}"""))
        val failure = repository.loginLocal("traveler", "secret").exceptionOrNull()
        assertEquals("비밀번호가 일치하지 않습니다.", failure?.message)
        server.enqueue(MockResponse().setResponseCode(401).setBody("인증 실패"))
        val fallback = repository.loginLocal("traveler", "secret").exceptionOrNull()
        assertEquals("로그인에 실패했습니다.", fallback?.message)
    }

    @Test
    fun duplicateChecksAndSignupUsePlainTextResponses() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody("사용 가능한 닉네임입니다."))
        server.enqueue(MockResponse().setBody("회원가입이 완료되었습니다."))
        assertEquals(DuplicateCheck.DUPLICATE, repository.checkUserId("traveler"))
        assertEquals(DuplicateCheck.ERROR, repository.checkNickname("여행자"))
        assertEquals(DuplicateCheck.AVAILABLE, repository.checkNickname("여행자"))
        val signup = SignupRequest("traveler", "user@example.org", "secret", "여행자")
        assertTrue(repository.signup(signup))
        assertPost("/api/users/checkUserId", mapOf("userId" to "traveler"))
        repeat(2) {
            assertPost("/api/users/checkNickname", mapOf("nickname" to "여행자"))
        }
        assertPost(
            "/api/users/signup",
            mapOf(
                "userId" to signup.userId,
                "email" to signup.email,
                "password" to signup.password,
                "nickname" to signup.nickname
            )
        )
    }

    @Test
    fun publicRequestsIgnoreStoredSessionEvenOnExpired401() {
        val paths = listOf(
            "/api/auth/login",
            "/api/auth/login/oauth",
            "/api/users/signup",
            "/api/users/checkUserId",
            "/api/users/checkNickname",
            "/api/auth/refresh"
        )
        paths.forEach { path ->
            server.enqueue(expired())
            assertEquals(401, execute(path))
            assertNull(nextRequest().getHeader("Authorization"))
        }
        assertEquals(paths.size, server.requestCount)
        assertOriginalTokens()
    }

    @Test
    fun oauthSignupUsesTemporaryTokenAndReportsExpiry() {
        server.enqueue(expired("ERR_TEMP_TOKEN_EXPIRED"))
        assertEquals(401, execute("/api/users/signup/oauth", "Bearer temporary"))
        assertEquals("Bearer temporary", nextRequest().getHeader("Authorization"))
        assertEquals(listOf(SessionExpiry.TEMP_TOKEN), expiries)
        assertNull(store.access)
    }

    @Test
    fun refreshRotatesTokensAndRetriesOriginalRequest() {
        server.enqueue(expired())
        server.enqueue(rotated())
        server.enqueue(MockResponse())
        assertEquals(200, execute("/api/users/me"))
        assertEquals("Bearer old", nextRequest().getHeader("Authorization"))
        val refresh = nextRequest()
        assertEquals("/api/auth/refresh", refresh.path)
        assertEquals("POST", refresh.method)
        assertEquals("refreshToken=original", refresh.getHeader("Cookie"))
        assertNull(refresh.getHeader("Authorization"))
        val retry = nextRequest()
        assertEquals("/api/users/me", retry.path)
        assertEquals("Bearer new", retry.getHeader("Authorization"))
        assertEquals("new", store.access)
        assertEquals("rotated", store.refresh)
    }

    @Test
    fun expiredJwtOnForbiddenRefreshesAndRetriesOnce() {
        val access = jwt("""{"exp":${NOW_SECONDS - 1},"sub":"A~"}""")
        assertTrue('-' in access && '=' !in access)
        store.access = access
        server.enqueue(forbidden())
        server.enqueue(rotated())
        server.enqueue(MockResponse())
        assertEquals(200, execute("/api/users/me"))
        assertEquals("Bearer $access", nextRequest().getHeader("Authorization"))
        assertEquals("/api/auth/refresh", nextRequest().path)
        assertEquals("Bearer new", nextRequest().getHeader("Authorization"))
        assertEquals(3, server.requestCount)
        assertEquals("new", store.access)
        assertEquals("rotated", store.refresh)
        assertTrue(expiries.isEmpty())
    }

    @Test
    fun unexpiredJwtOnForbiddenPreservesResponseAndSession() {
        val access = jwt("""{"exp":${NOW_SECONDS + 1}}""")
        store.access = access
        server.enqueue(forbidden().setBody("권한 없음"))
        val request = Request.Builder().url(server.url("/api/users/me")).build()
        client.newCall(request).execute().use {
            assertEquals(403, it.code)
            assertEquals("권한 없음", it.body?.string())
        }
        assertEquals(1, server.requestCount)
        assertEquals(access, store.access)
        assertEquals("original", store.refresh)
        assertTrue(expiries.isEmpty())
    }

    @Test
    fun unreadableJwtExpiryNeverTriggersRefresh() {
        val tokens = listOf(
            "opaque-token",
            "header.%.signature",
            jwt("not json"),
            jwt("""{"sub":"traveler"}"""),
            jwt("""{"exp":"$NOW_SECONDS"}"""),
            jwt("""{"exp":null}"""),
            jwt("""{"exp":false}"""),
            jwt("""{"exp":0}""") + ".extra"
        )
        tokens.forEach { token ->
            store.access = token
            server.enqueue(forbidden())
            assertEquals(403, execute("/api/users/me"))
            assertEquals(token, store.access)
            assertEquals("original", store.refresh)
        }
        assertEquals(tokens.size, server.requestCount)
        assertTrue(expiries.isEmpty())
    }

    @Test
    fun forbiddenOutsideStoredSessionRequestsNeverRefreshes() {
        val access = jwt("""{"exp":0}""")
        store.access = access
        val requests = listOf(
            "/api/auth/login" to null,
            "/api/auth/refresh" to null,
            "/api/auth/logout" to null,
            "/api/users/signup/oauth" to "Bearer temporary",
            "/api/users/me" to "Bearer another-token"
        )
        requests.forEach { (path, authorization) ->
            server.enqueue(forbidden())
            assertEquals(403, execute(path, authorization))
        }
        assertEquals(requests.size, server.requestCount)
        assertEquals(access, store.access)
        assertEquals("original", store.refresh)
        assertTrue(expiries.isEmpty())
    }

    @Test
    fun repeatedUnauthorizedOrForbiddenAfterRefreshIsReturnedWithoutAnotherAttempt() {
        listOf(403, 401).forEachIndexed { index, status ->
            val access = jwt("""{"exp":$NOW_SECONDS}""")
            val renewed = jwt("""{"exp":${NOW_SECONDS - 1}}""")
            store.saveTokens(access, "original")
            server.enqueue(forbidden())
            server.enqueue(rotated(renewed))
            server.enqueue(if (status == 403) forbidden() else expired())
            assertEquals(status, execute("/api/users/me"))
            assertEquals((index + 1) * 3, server.requestCount)
            assertEquals(renewed, store.access)
            assertEquals("rotated", store.refresh)
            assertTrue(expiries.isEmpty())
        }
    }

    @Test
    fun concurrentExpiredJwtForbiddenResponsesShareOneRefresh() = runBlocking {
        store.access = jwt("""{"exp":${NOW_SECONDS - 1}}""")
        assertSingleRefresh(rotated(), 200, ::forbidden)
        assertEquals("new", store.access)
        assertEquals("rotated", store.refresh)
        assertTrue(expiries.isEmpty())
    }

    @Test
    fun streamRejectedBeforeStartRefreshesOnceAndReusesTurnHeadersAndBody() = runBlocking {
        val conversation = ConversationRepository(retrofit, testCatalog)
        val conversationId = UUID.randomUUID().toString()
        val turn = streamTurn()
        listOf(expired(), forbidden()).forEachIndexed { index, rejection ->
            val access = if (index == 0) "opaque-token" else jwt("""{"exp":${NOW_SECONDS - 1}}""")
            store.saveTokens(access, "original")
            server.enqueue(rejection)
            server.enqueue(rotated())
            val complete = answer()
            server.enqueue(
                MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("event: COMPLETE\ndata: $complete\n\n")
            )
            val response = conversation.turn(conversationId, turn, {}, {}, {})
            assertEquals(complete.get("message").asString, response.message)
            val original = nextRequest()
            val refresh = nextRequest()
            val retry = nextRequest()
            assertEquals("/api/v1/conversation/turns/stream", original.path)
            assertEquals("POST", original.method)
            assertEquals("Bearer $access", original.getHeader("Authorization"))
            assertEquals("/api/auth/refresh", refresh.path)
            assertEquals("refreshToken=original", refresh.getHeader("Cookie"))
            assertEquals("Bearer new", retry.getHeader("Authorization"))
            assertEquals(original.path, retry.path)
            assertEquals(original.method, retry.method)
            assertEquals(conversationId, original.getHeader("X-Conversation-Id"))
            assertEquals(conversationId, retry.getHeader("X-Conversation-Id"))
            val key = requireNotNull(original.getHeader("Idempotency-Key"))
            assertEquals(key, retry.getHeader("Idempotency-Key"))
            assertEquals(original.body.readUtf8(), retry.body.readUtf8())
            assertEquals((index + 1) * 3, server.requestCount)
        }
        assertTrue(expiries.isEmpty())
    }

    @Test
    fun startedStreamNeverRetriesWhenDisconnectedBeforeComplete() = runBlocking {
        val conversation = ConversationRepository(retrofit, testCatalog)
        val access = jwt("""{"exp":${NOW_SECONDS - 1}}""")
        store.access = access
        val phases = mutableListOf<Phase>()
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("event: STATUS\ndata: \"ACCEPTED\"\n\nevent: COMPLETE\ndata: ${answer()}\n\n")
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        )
        val failure = runCatching {
            conversation.turn(UUID.randomUUID().toString(), streamTurn(), { phases.add(it) }, {}, {})
        }.exceptionOrNull()
        assertEquals(listOf(Phase.ACCEPTED), phases)
        assertTrue(failure is IOException)
        assertEquals(INTERRUPTED, failure?.message)
        assertEquals("Bearer $access", nextRequest().getHeader("Authorization"))
        assertEquals(1, server.requestCount)
        assertEquals(access, store.access)
        assertEquals("original", store.refresh)
        assertTrue(expiries.isEmpty())
    }

    private fun streamTurn() = Turn(
        message = "여행지 추천",
        history = emptyList(),
        searchContext = SearchFilters().context(null),
        intentHint = Intent.AUTO,
        planningRequest = null,
        displayedResult = null,
        location = null
    )

    @Test
    fun overlappingFailuresRefreshOnce() = runBlocking {
        assertSingleRefresh(rotated(), 200)
    }

    @Test
    fun overlappingFailuresShareTransientRefreshFailure() = runBlocking {
        assertSingleRefresh(MockResponse().setResponseCode(503), 401)
        assertOriginalTokens()
    }

    private suspend fun assertSingleRefresh(
        refreshResponse: MockResponse,
        expectedStatus: Int,
        rejection: () -> MockResponse = { expired() }
    ) = coroutineScope {
        val count = 4
        val originals = CountDownLatch(count)
        val refreshes = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/auth/refresh") {
                    refreshes.incrementAndGet()
                    return refreshResponse
                }
                if (request.getHeader("Authorization") == "Bearer new") return MockResponse()
                originals.countDown()
                if (!originals.await(2, TimeUnit.SECONDS)) return MockResponse().setResponseCode(500)
                return rejection()
            }
        }
        val statuses = List(count) { async(Dispatchers.IO) { execute("/api/users/me") } }.awaitAll()
        assertEquals(List(count) { expectedStatus }, statuses)
        assertEquals(1, refreshes.get())
        val retries = if (expectedStatus == 200) count else 0
        assertEquals(count + retries + 1, server.requestCount)
    }

    @Test
    fun transientRefreshFailuresKeepTokens() {
        listOf(
            MockResponse().setResponseCode(503),
            MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE),
            MockResponse().setBody("""{"accessToken":"new"}""")
        ).forEach { failure ->
            server.enqueue(expired())
            server.enqueue(failure)
            assertEquals(401, execute("/api/users/me"))
            assertOriginalTokens()
        }
    }

    @Test
    fun rejectedRefreshClearsSessionAndNotifiesOnce() {
        server.enqueue(expired())
        server.enqueue(expired("ERR_USER_INVALID"))
        assertEquals(401, execute("/api/users/me"))
        assertNull(store.access)
        assertNull(store.refresh)
        assertEquals(listOf(SessionExpiry.REFRESH_TOKEN), expiries)
    }

    @Test
    fun expiredRefreshReportedAsBadRequestClearsSession() {
        server.enqueue(expired())
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"code":"ERR_BAD_REQUEST","message":"유효하지 않거나 만료된 Refresh Token입니다. 다시 로그인해주세요."}"""
            )
        )
        assertEquals(401, execute("/api/users/me"))
        assertNull(store.access)
        assertEquals(listOf(SessionExpiry.REFRESH_TOKEN), expiries)
    }

    @Test
    fun expiredAccessWithoutRefreshTokenEndsSession() {
        store.refresh = null
        server.enqueue(expired())
        assertEquals(401, execute("/api/users/me"))
        assertEquals(1, server.requestCount)
        assertNull(store.access)
        assertEquals(listOf(SessionExpiry.REFRESH_TOKEN), expiries)
    }

    @Test
    fun nonRefreshableUnauthorizedResponsesEndSessionWithoutRetry() {
        val failures = listOf(
            expired("ERR_TOKEN_INVALID"),
            expired("ERR_REFRESH_TOKEN_EXPIRED"),
            MockResponse().setResponseCode(401).setBody("{}"),
            MockResponse().setResponseCode(401)
        )
        failures.forEachIndexed { index, failure ->
            store.saveTokens("old", "original")
            server.enqueue(failure)
            assertEquals(401, execute("/api/users/me"))
            assertNull(store.access)
            assertNull(store.refresh)
            assertEquals(List(index + 1) { SessionExpiry.REFRESH_TOKEN }, expiries)
        }
        assertEquals(failures.size, server.requestCount)
    }

    @Test
    fun unauthorizedResponseForOldTokenKeepsNewSession() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                store.saveTokens("new", "rotated")
                return expired("ERR_TOKEN_INVALID")
            }
        }
        assertEquals(401, execute("/api/users/me"))
        assertEquals("Bearer old", nextRequest().getHeader("Authorization"))
        assertEquals("new", store.access)
        assertEquals("rotated", store.refresh)
        assertTrue(expiries.isEmpty())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun logoutAndTemporarySignupUnauthorizedResponsesKeepSession() {
        server.enqueue(expired("ERR_TOKEN_INVALID"))
        server.enqueue(expired("ERR_TOKEN_INVALID"))
        assertEquals(401, execute("/api/auth/logout"))
        assertEquals(401, execute("/api/users/signup/oauth", "Bearer temporary"))
        assertEquals(2, server.requestCount)
        assertOriginalTokens()
    }

    @Test
    fun logoutClearsTokensEvenWithoutResponse() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        repository.logout()
        val request = nextRequest()
        assertEquals("/api/auth/logout", request.path)
        assertEquals("POST", request.method)
        assertEquals("Bearer old", request.getHeader("Authorization"))
        assertNull(store.access)
        assertNull(store.refresh)
        assertTrue(expiries.isEmpty())
    }

    @Test
    fun basicLoggingRemovesQueryFromRequestAndResponse() {
        server.enqueue(MockResponse().setBody("private"))
        val path = "/api/routes?lat=37.123&lng=127.123"
        assertEquals(200, execute(path))
        assertEquals(path, nextRequest().path)
        assertTrue(logs.any { "--> GET" in it && "/api/routes" in it })
        assertTrue(logs.any { "<-- 200" in it && "/api/routes" in it })
        assertFalse(logs.any { "?" in it || "37.123" in it || "127.123" in it || "private" in it })
    }

    @Test
    fun editedValuesInvalidateChecksAndLateResponses() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val viewModel = SignupViewModel(repository)
            server.enqueue(MockResponse().setBody("사용 가능").setBodyDelay(200, TimeUnit.MILLISECONDS))
            viewModel.updateUserId("traveler")
            viewModel.checkUserId()
            nextRequest()
            viewModel.updateUserId("changed")
            viewModel.updateUserId("traveler")
            server.enqueue(MockResponse().setResponseCode(409))
            viewModel.checkUserId()
            withTimeout(2000) {
                viewModel.form.first { it.userIdCheck == DuplicateCheck.DUPLICATE }
            }
            viewModel.updateUserId("new")
            assertNull(viewModel.form.value.userIdCheck)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun execute(path: String, authorization: String? = null): Int {
        val builder = Request.Builder().url(server.url(path))
        if (authorization != null) builder.header("Authorization", authorization)
        return client.newCall(builder.build()).execute().use { it.code }
    }

    private fun nextRequest(): RecordedRequest = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))

    private fun assertPost(path: String, expected: Map<String, String>) {
        val request = nextRequest()
        assertEquals("POST", request.method)
        assertEquals(path, request.path)
        assertNull(request.getHeader("Authorization"))
        assertEquals(expected, gson.fromJson(request.body.readUtf8(), Map::class.java))
    }

    private fun assertOriginalTokens() {
        assertEquals("old", store.access)
        assertEquals("original", store.refresh)
        assertTrue(expiries.isEmpty())
    }

    private fun expired(code: String = "ERR_ACCESS_TOKEN_EXPIRED") =
        MockResponse().setResponseCode(401).setBody("""{"code":"$code"}""")

    // 실제 서버의 403에는 본문이 있다. 비워 두면 앞 응답을 닫지 않고 재발급하는 잘못을 잡지 못한다.
    private fun forbidden() = MockResponse().setResponseCode(403)
        .setBody("""{"status":403,"error":"Forbidden"}""")

    private fun jwt(payload: String): String {
        val header = """{"alg":"HS256"}""".encodeUtf8().base64Url().trimEnd('=')
        val claims = payload.encodeUtf8().base64Url().trimEnd('=')
        return "$header.$claims.signature"
    }

    private fun rotated(access: String = "new") = MockResponse()
        .setBody("""{"accessToken":"$access"}""")
        .addHeader("Set-Cookie", "refreshToken=rotated; HttpOnly")

    private fun loginResponse() = MockResponse().setBody(
        """{"accessToken":"local","uid":"user-1","nickname":"여행자","role":"USER",
            "profileImgUrl":"photo","email":"user@example.org"}"""
    )

    private class MemoryStore : AuthStore {
        @Volatile var access: String? = "old"
        @Volatile var refresh: String? = "original"
        var uid: String? = null

        override fun getAccessToken() = access
        override fun getRefreshToken() = refresh
        override fun saveTokens(accessToken: String, refreshToken: String) {
            access = accessToken
            refresh = refreshToken
        }

        override fun saveUid(uid: String) {
            this.uid = uid
        }

        override fun clearUser() {
            access = null
            refresh = null
            uid = null
        }
    }
}
