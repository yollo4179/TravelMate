package com.ssafy.travelmate.conversation

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.ssafy.travelmate.base.parseAuthError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.QueryMap
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

interface ConversationApi {
    @GET("api/v1/conversation/options")
    suspend fun options(): JsonObject

    @GET("api/v1/recommendation-jobs/{jobId}")
    suspend fun job(@Path("jobId") jobId: String): JsonObject

    @GET("api/routes/walkway")
    suspend fun walkway(
        @QueryMap coordinates: Map<String, Double>,
        @Query("preference") preference: WalkwayPreference
    ): JsonObject

    @GET("api/routes/transport")
    suspend fun transport(@QueryMap coordinates: Map<String, Double>): JsonObject
}

class ConversationRepository(
    retrofit: Retrofit,
    val catalog: LiLiCatalog
) {
    private val api = retrofit.create(ConversationApi::class.java)
    private val streamUrl = requireNotNull(retrofit.baseUrl().resolve("api/v1/conversation/turns/stream"))
    private val streamClient = (retrofit.callFactory() as OkHttpClient).newBuilder()
        .readTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build()
    private val gson = GsonBuilder().serializeNulls().create()

    suspend fun options(): Options = parseOptions(api.options())

    suspend fun routes(origin: Position, destination: Position, name: String): RouteDisplay =
        api.routes(origin, destination, name)

    suspend fun turn(
        conversationId: String,
        turn: Turn,
        onPhase: (Phase) -> Unit,
        onResult: (JsonObject) -> Unit = {},
        onMessage: (String) -> Unit
    ): Reply {
        val answer = StringBuilder()
        var completed: Reply? = null
        stream(conversationId, turn).collect { event ->
            when (event.type) {
                EventType.STATUS -> Phase.entries.find { it.name == event.payload.asString }?.let(onPhase)
                EventType.RESULT -> onResult(event.payload.asJsonObject)
                EventType.ANSWER_DELTA -> {
                    answer.append(event.payload.asString)
                    val visible = partialAnswerMessage(answer.toString())
                    if (visible.isNotEmpty()) onMessage(visible)
                }
                EventType.COMPLETE -> {
                    require(event.payload.isJsonObject) { CONTRACT_ERROR }
                    completed = validateReply(event.payload.asJsonObject, catalog)
                }
                EventType.ERROR -> error(STREAM_FAILURE)
            }
        }
        return checkNotNull(completed) { INTERRUPTED }
    }

    private fun stream(conversationId: String, turn: Turn): Flow<StreamEvent> = callbackFlow {
        val request = Request.Builder()
            .url(streamUrl)
            .header("Accept", "text/event-stream")
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .header("X-Conversation-Id", conversationId)
            .post(TurnBody(gson.toJson(turn)))
            .build()
        val call = streamClient.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                close(IOException("대화 요청을 처리하지 못했습니다."))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        val body = it.body
                        if (!it.isSuccessful || body == null) {
                            val message = body?.string()?.let(::parseAuthError)?.message
                            throw IOException(message ?: "대화 요청을 처리하지 못했습니다. (${it.code})")
                        }
                        if (body.contentType()?.subtype != "event-stream") {
                            throw IOException("실시간 응답을 받을 수 없습니다.")
                        }
                        readConversationEvents(body.source()) { event ->
                            if (trySendBlocking(event).isFailure) throw IOException(INTERRUPTED)
                        }
                    }
                    close()
                } catch (failure: IOException) {
                    close(failure)
                } catch (_: RuntimeException) {
                    close(IOException(STREAM_FAILURE))
                }
            }
        })
        awaitClose { call.cancel() }
    }.buffer(0)

    suspend fun followRecommendation(
        jobId: String,
        onCards: (JsonObject) -> Unit,
        onConfirmed: (Reply) -> Unit
    ): JobOutcome = followJob(
        readJob = {
            try {
                api.job(jobId)
            } catch (failure: HttpException) {
                val message = failure.response()?.errorBody()?.use { parseAuthError(it.string())?.message }
                throw IOException(message ?: "추천 결과를 읽지 못했습니다.")
            }
        },
        catalog = catalog,
        onCards = onCards,
        onConfirmed = onConfirmed
    )

    private class TurnBody(private val json: String) : RequestBody() {
        override fun contentType() = "application/json; charset=utf-8".toMediaType()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            sink.writeUtf8(json)
        }
    }
}

private const val POLL_MS = 500L
private const val WAIT_MS = 180_000L
private const val JOB_FAILURE = "추천 결과를 만들지 못했어요. 잠시 후 다시 물어봐 줘."
private const val JOB_TIMEOUT = "추천 결과가 늦어지고 있어요. 잠시 후 다시 물어봐 줘."

data class JobOutcome(val result: Reply?, val error: String? = null)

internal suspend fun followJob(
    readJob: suspend () -> JsonObject,
    catalog: LiLiCatalog,
    onCards: (JsonObject) -> Unit,
    onConfirmed: (Reply) -> Unit
): JobOutcome {
    var confirmed: Reply? = null
    var cardsShown = false
    try {
        val outcome = withTimeoutOrNull<JobOutcome>(WAIT_MS) {
            while (isActive) {
                val job = readJob()
                val status = JobStatus.entries.firstOrNull { it.name == job.string("status") }
                if (status == JobStatus.SUCCEEDED) {
                    job.objectAt("result")?.let {
                        return@withTimeoutOrNull JobOutcome(validateReply(it, catalog))
                    }
                }
                if (status == JobStatus.FAILED || status == JobStatus.SUCCEEDED) {
                    val message = job.string("errorMessage")?.takeIf { it.isNotBlank() } ?: JOB_FAILURE
                    return@withTimeoutOrNull JobOutcome(confirmed, message)
                }
                val preview = job.objectAt("preview")
                if (status == JobStatus.RUNNING && preview != null && confirmed == null) {
                    val answer = preview.objectAt("answer")
                    if (answer != null) {
                        val reply = validateReply(answer, catalog)
                        onConfirmed(reply)
                        confirmed = reply
                    } else if (!cardsShown && preview.string("type") != null &&
                        preview.arrayAt("items")?.size()?.let { it > 0 } == true
                    ) {
                        onCards(preview)
                        cardsShown = true
                    }
                }
                delay(POLL_MS)
            }
            throw CancellationException()
        }
        return outcome ?: JobOutcome(confirmed, JOB_TIMEOUT)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        return JobOutcome(confirmed ?: throw failure, JOB_TIMEOUT)
    }
}
