package com.ssafy.travelmate.conversation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonObject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import javax.inject.Inject

const val WITHOUT_BODY = "몸 상태는 빼고 찾아보기"
const val MORE_CANDIDATES = "다른 후보 더 보기"
internal const val DENIED = "알겠어, 위치는 쓰지 않을게. 대신 어디를 기준으로 찾을까? \"창경궁 근처\"나 \"종로에서\"처럼 장소나 구 이름을 넣어서 말해 줘."
internal const val UNAVAILABLE = "지금 위치를 확인하지 못했어. 어디를 기준으로 찾을까? \"창경궁 근처\"나 \"종로에서\"처럼 장소나 구 이름을 넣어서 말해 줘."
private const val FALLBACK = "서버 대체 응답입니다. 모델 설명은 생성되지 않았습니다."
private const val POSITION_TIMEOUT_MS = 10_000L

data class Bubble(
    val role: Role,
    val text: String,
    val spoken: String = text,
    val citations: List<Citation> = emptyList()
)

enum class SearchMenu { REGION, CITY }

data class ConversationState(
    val options: Options? = null,
    val optionsError: String = "",
    val filters: SearchFilters = SearchFilters(),
    val times: PlanningTimes = PlanningTimes(),
    val intent: Intent = Intent.AUTO,
    val draft: String = "",
    val messages: List<Bubble> = emptyList(),
    val live: String = "",
    val progress: String = "",
    val error: String = "",
    val reply: Reply? = null,
    val displayed: DisplayedResult? = null,
    val searchedLocation: LocationGuide? = null,
    val here: Position? = null,
    val selected: Place? = null,
    val route: RouteDisplay? = null,
    val mapError: String? = null,
    val permissionRequested: Boolean = false,
    val settingsOpen: Boolean = false,
    val menu: SearchMenu? = null,
    val clipped: Set<String> = emptySet(),
    val expanded: Set<String> = emptySet()
) {
    val busy get() = progress.isNotEmpty()
    val areas get() = options?.areas.orEmpty()
    val scope get() = scopeLabel(filters, searchedLocation, areas)
    val choices get() = if (busy) emptyList() else reply?.choices(areas).orEmpty()

    fun history(): List<HistoryMessage> = messages.takeLast(20).map {
        HistoryMessage(it.role, it.spoken.ifEmpty { it.text })
    }
}

private data class Question(
    val text: String,
    val history: List<HistoryMessage>,
    val location: SearchLocation
)

@HiltViewModel
class ConversationViewModel @Inject constructor(
    private val repository: ConversationRepository,
    private val positionSource: PositionSource,
    recognizer: SpeechToText,
    player: TextToSpeechPlayer
) : ViewModel() {
    val catalog get() = repository.catalog
    private val _state = MutableStateFlow(ConversationState())
    val state = _state.asStateFlow()
    private val voice = ConversationVoice(recognizer, player) { text ->
        _state.update { it.copy(draft = appendSpeech(it.draft, text)) }
    }
    val voiceState = voice.state
    private val conversationId = UUID.randomUUID().toString()
    private var lastQuestion: Question? = null
    private var lastJobId: String? = null
    private var kakaoPlaceId: String? = null
    private var permission: CompletableDeferred<Boolean>? = null
    private var activeTurn: Job? = null
    private var optionsJob: Job? = null
    private var routeJob: Job? = null

    init {
        loadOptions()
    }

    private fun loadOptions() {
        if (_state.value.options != null || optionsJob?.isActive == true) return
        optionsJob = viewModelScope.launch {
            try {
                val options = repository.options()
                _state.update {
                    it.copy(
                        options = options,
                        optionsError = "",
                        filters = it.filters.copy(radius = it.filters.radius.coerceIn(options.radius.min, options.radius.max))
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                optionsJob = null
                _state.update { it.copy(optionsError = OPTIONS_ERROR) }
            }
        }
    }

    fun setDraft(text: String) {
        if (!_state.value.busy && text.length <= MAX_DRAFT_LENGTH) _state.update { it.copy(draft = text) }
    }

    fun onVoiceScreenVisible() = voice.onVisible()

    fun onVoiceScreenHidden() = voice.onHidden()

    fun microphonePressed(granted: Boolean): Boolean {
        if (_state.value.busy) return false
        return voice.microphonePressed(granted)
    }

    fun microphonePermissionResult(granted: Boolean, canAskAgain: Boolean) {
        voice.permissionResult(granted, canAskAgain)
    }

    fun toggleReading() = voice.toggleReading()

    override fun onCleared() {
        voice.onHidden()
        super.onCleared()
    }

    fun setIntent(intent: Intent) {
        _state.update { it.copy(intent = intent) }
    }

    fun openSettings(open: Boolean) {
        _state.update { it.copy(settingsOpen = open, menu = null, mapError = null) }
        if (open) loadOptions()
    }

    fun menu(menu: SearchMenu?) {
        _state.update { it.copy(menu = menu) }
    }

    fun setClipped(key: String, clipped: Boolean) {
        _state.update {
            if (clipped == (key in it.clipped)) return@update it
            it.copy(clipped = if (clipped) it.clipped + key else it.clipped - key)
        }
    }

    fun toggleExpanded(key: String) {
        _state.update {
            it.copy(expanded = if (key in it.expanded) it.expanded - key else it.expanded + key)
        }
    }

    fun setFilters(filters: SearchFilters) {
        if (filters.center != _state.value.filters.center) clearRoute()
        _state.update { current ->
            val changed = filters.region != current.filters.region
            val next = if (changed) filters.copy(city = "") else filters
            val scopeChanged = scopeLabel(next, null) != scopeLabel(current.filters, null) ||
                next.useArea && next.center != current.filters.center
            current.copy(filters = next, searchedLocation = if (scopeChanged) null else current.searchedLocation)
        }
    }

    fun movePin(position: Position) {
        if (position == _state.value.filters.center) clearRoute()
        setFilters(_state.value.filters.copy(center = position))
    }

    fun setMapError(message: String?) {
        _state.update { it.copy(mapError = message) }
    }

    fun showRoute(place: Place) {
        val destination = place.position() ?: return
        val origin = _state.value.filters.center
        if (!_state.value.settingsOpen) openSettings(true)
        routeJob?.cancel()
        _state.update {
            it.copy(
                route = RouteDisplay("${place.name}까지 경로를 찾는 중…")
            )
        }
        routeJob = viewModelScope.launch {
            val result = repository.routes(origin, destination, place.name)
            ensureActive()
            _state.update { it.copy(route = result) }
        }
    }

    private fun clearRoute() {
        routeJob?.cancel()
        routeJob = null
        _state.update { it.copy(route = null) }
    }

    fun setTimes(times: PlanningTimes) {
        _state.update { it.copy(times = times) }
    }

    fun select(place: Place?) {
        _state.update { current ->
            current.copy(selected = place?.takeUnless { it.placeId == current.selected?.placeId })
        }
    }

    fun send() {
        val current = _state.value
        val text = current.draft.trim()
        if (current.busy || text.isBlank()) return
        val question = Question(
            text = text,
            history = current.history(),
            location = SearchLocation(
                selectedPlaceId = current.selected?.placeId,
                kakaoPlaceId = kakaoPlaceId,
                previous = previous(PreviousUse.CONTEXT.name)
            )
        )
        ask(question, Bubble(Role.USER, text), restoreDraft = true)
    }

    private fun previous(use: String) = lastJobId?.let { PreviousSearch(it, use) }

    fun choose(choice: SearchChoice) {
        val question = lastQuestion ?: return
        if (_state.value.busy) return
        if (choice.use == PreviousUse.WHOLE_REGION.name) {
            setFilters(_state.value.filters.copy(city = "", useArea = false))
        }
        val base = question.location
        val location = base.copy(
            selectedPlaceId = choice.location.selectedPlaceId ?: base.selectedPlaceId,
            kakaoPlaceId = choice.location.kakaoPlaceId ?: base.kakaoPlaceId,
            radiusMeters = choice.location.radiusMeters ?: base.radiusMeters,
            previous = previous(choice.use)
        )
        ask(question.copy(location = location), Bubble(Role.USER, choice.label, choice.spoken))
    }

    fun searchWithoutBodyCondition() {
        val question = lastQuestion ?: return
        if (_state.value.busy) return
        val location = question.location.copy(previous = previous(PreviousUse.WITHOUT_BODY_CONDITION.name))
        ask(question.copy(text = WITHOUT_BODY, location = location), Bubble(Role.USER, WITHOUT_BODY))
    }

    fun showUnconfirmed() {
        val current = _state.value
        if (current.busy) return
        val reply = current.reply ?: return
        val section = reply.unconfirmed ?: return
        val line = section.line ?: return
        clearRoute()
        val raw = reply.raw.deepCopy().apply {
            remove("unconfirmed")
            remove("partlyConfirmed")
            add("items", reply.raw.getAsJsonObject("unconfirmed").get("items"))
            add("placeNotes", reply.raw.getAsJsonObject("unconfirmed").get("placeNotes"))
            addProperty("emotion", line.emotion)
        }
        _state.update {
            it.copy(
                reply = Reply(raw),
                displayed = displayedResult(lastJobId, section.items),
                messages = it.messages + listOf(Bubble(Role.USER, MORE_CANDIDATES), Bubble(Role.ASSISTANT, line.text))
            )
        }
    }

    fun checkPlanningJob() {
        val jobId = _state.value.reply?.takeIf { it.type == ReplyType.PLANNING_JOB }?.jobId ?: return
        if (_state.value.busy) return
        setIntent(Intent.PLAN)
        setDraft("작업 ${jobId}의 현재 상태와 완성된 초안을 확인해줘.")
        send()
    }

    fun cancel() {
        voice.stopForTurn()
        activeTurn?.cancel()
    }

    private fun ask(question: Question, said: Bubble, restoreDraft: Boolean = false) {
        voice.stopForTurn()
        val before = _state.value
        val previousJob = lastJobId
        val previousAnchor = kakaoPlaceId
        val previousQuestion = lastQuestion
        lastQuestion = question
        _state.update {
            it.copy(
                messages = it.messages + said,
                draft = if (restoreDraft) "" else it.draft,
                error = "",
                progress = "질문을 읽고 있어요"
            )
        }
        activeTurn = viewModelScope.launch {
            try {
                var reply = requestTurn(question)
                if (reply?.location?.status == LocationStatus.NEED_LOCATION) {
                    val current = getPosition()
                    if (current == null) {
                        if (restoreDraft) _state.update { it.copy(draft = before.draft) }
                        return@launch
                    }
                    val retry = question.copy(
                        location = question.location.copy(current = current, previous = previous(PreviousUse.REPEAT.name))
                    )
                    lastQuestion = retry
                    _state.update { it.copy(here = current, messages = before.messages + said) }
                    reply = requestTurn(retry)
                }
                if (reply == null && restoreDraft) _state.update { it.copy(draft = before.draft) }
            } catch (failure: Exception) {
                lastJobId = previousJob
                kakaoPlaceId = previousAnchor
                lastQuestion = previousQuestion
                val message = when (failure) {
                    is CancellationException -> ""
                    is IOException, is IllegalStateException, is IllegalArgumentException -> failure.message.orEmpty()
                    else -> "요청을 완료하지 못했습니다."
                }
                if (_state.value.reply !== before.reply) clearRoute()
                _state.update {
                    it.copy(
                        messages = before.messages,
                        draft = before.draft,
                        reply = before.reply,
                        displayed = before.displayed,
                        searchedLocation = before.searchedLocation,
                        error = message
                    )
                }
                if (failure is CancellationException) throw failure
            } finally {
                permission = null
                _state.update { it.copy(progress = "", live = "", permissionRequested = false) }
            }
        }
    }

    fun onPermissionResult(granted: Boolean) {
        permission?.complete(granted)
    }

    fun permissionLaunched() {
        _state.update { it.copy(permissionRequested = false) }
    }

    private suspend fun getPosition(): Position? {
        _state.update { it.copy(progress = "위치를 써도 되는지 기다리고 있어요") }
        if (!positionSource.hasPermission()) {
            val response = CompletableDeferred<Boolean>()
            permission = response
            _state.update { it.copy(permissionRequested = true) }
            val granted = response.await()
            permission = null
            _state.update { it.copy(permissionRequested = false) }
            if (!granted) {
                _state.update { it.copy(messages = it.messages + Bubble(Role.ASSISTANT, DENIED)) }
                return null
            }
        }
        val current = try {
            withTimeoutOrNull(POSITION_TIMEOUT_MS) { positionSource.locate() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (current == null) _state.update { it.copy(messages = it.messages + Bubble(Role.ASSISTANT, UNAVAILABLE)) }
        return current
    }

    private suspend fun requestTurn(question: Question): Reply? {
        val current = _state.value
        val context = current.filters.context(current.options?.radius)
        val turn = Turn(
            message = question.text,
            history = question.history,
            searchContext = context,
            intentHint = current.intent,
            planningRequest = current.times.request(context),
            displayedResult = current.displayed,
            location = question.location.orNull()
        )
        _state.update { it.copy(progress = "질문을 읽고 있어요") }
        val result = repository.turn(
            conversationId = conversationId,
            turn = turn,
            onPhase = { phase ->
                val message = when (phase) {
                    Phase.ACCEPTED, Phase.SELECTING -> "질문을 읽고 있어요"
                    Phase.SEARCHING -> "장소를 찾고 조건에 맞는지 확인하고 있어요"
                    Phase.EXPLAINING -> "추천 이유를 정리하고 있어요"
                }
                _state.update { it.copy(progress = message) }
            },
            onMessage = { visible -> _state.update { it.copy(live = visible) } }
        )
        showReply(result)
        if (result.fallback) _state.update { it.copy(error = FALLBACK) }
        if (result.type != ReplyType.RECOMMENDATION_JOB) return result
        return followRecommendation(requireNotNull(result.jobId))
    }

    private suspend fun followRecommendation(jobId: String): Reply? {
        _state.update { it.copy(progress = "장소를 찾고 조건에 맞는지 확인하고 있어요") }
        var confirmed: Reply? = null
        val outcome = repository.followRecommendation(
            jobId = jobId,
            onCards = { preview ->
                showCards(preview, jobId)
                _state.update { it.copy(progress = "추천 이유를 정리하고 있어요") }
            },
            onConfirmed = { answer ->
                confirmed = answer
                showReply(answer, jobId)
                _state.update { it.copy(progress = "조건이 딱 확인되지는 않아도 볼 만한 곳을 찾고 있어요") }
            }
        )
        val result = outcome.result
        if (result == null) {
            _state.update { it.copy(error = outcome.error.orEmpty()) }
            return null
        }
        if (result !== confirmed) showReply(result, jobId, replaceLast = confirmed != null)
        return result
    }

    private fun showCards(preview: JsonObject, jobId: String) {
        clearRoute()
        val reply = Reply(preview)
        _state.update {
            it.copy(
                reply = reply,
                displayed = if (reply.type == ReplyType.PLACES) displayedResult(jobId, reply.places) else it.displayed,
                searchedLocation = rememberScope(reply.location, it.searchedLocation)
            )
        }
    }

    private fun rememberScope(location: LocationGuide?, previous: LocationGuide?): LocationGuide? =
        if (location == null || location.applied != null) location else previous

    private fun showReply(reply: Reply, jobId: String? = null, replaceLast: Boolean = false) {
        clearRoute()
        if (jobId != null) lastJobId = jobId
        kakaoPlaceId = reply.location?.kakaoAnchor?.placeId ?: kakaoPlaceId
        val bubbles = reply.cuts.mapIndexed { index, cut ->
            Bubble(
                role = Role.ASSISTANT,
                text = cut.text,
                citations = if (index == reply.cuts.lastIndex && reply.notes.isEmpty()) reply.citations else emptyList()
            )
        }
        val previousText = _state.value.messages.lastOrNull()?.text
        _state.update {
            val messages = if (replaceLast) it.messages.dropLast(1) + bubbles.last() else it.messages + bubbles
            val displayed = if (reply.type == ReplyType.PLACES) {
                displayedResult(jobId ?: reply.primaryResultId, reply.places + reply.partlyConfirmed?.items.orEmpty())
            } else it.displayed
            it.copy(
                reply = reply,
                live = "",
                messages = messages,
                displayed = displayed,
                searchedLocation = if (jobId != null) rememberScope(reply.location, it.searchedLocation)
                    else it.searchedLocation
            )
        }
        if (!replaceLast) {
            voice.readVerified(bubbles.map { it.text })
        } else if (bubbles.last().text != previousText) {
            voice.readVerified(listOf(bubbles.last().text))
        }
    }
}
