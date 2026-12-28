<script setup>
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { useAuthStore } from '@/piniaStores/AuthStore'
import {
  Intent,
  IntentOptions,
  ReplyType,
  SelfExplainedTerminations,
  searchContext,
  planningRequest,
  displayedResult,
  dialogueCuts,
  partlyConfirmedPlaces,
  placeNoteLines,
  validateReply,
  districtLabel,
  LocationStatus,
  searchLocation,
  PreviousUse,
  plainText,
  locationChoices,
  nextSearchChoices,
  appliedLabel,
  scopeLabel,
} from '@/conversation/contracts'
import { TurnMilestone, startTurn, reached } from '@/conversation/turnTiming'
import { EmotionAssets, EmotionTags } from '@/conversation/character'
import { conversationTurnStream, conversationOptions, recommendationJob } from '@/conversation/service'
import { followJob } from '@/conversation/recommendation'
import { currentPosition, PositionFailure } from '@/conversation/currentPosition'
import PlaceCard from '@/conversation/PlaceCard.vue'
import RangeMap from '@/conversation/RangeMap.vue'
import KakaoRangeMap from '@/conversation/KakaoRangeMap.vue'
import {
  fetchWalkwayRoute,
  fetchTransportRoute,
  walkwayPath,
  fastestTransportMinutes,
  routeFailureText,
} from '@/Services/RouteService'
import { KakaoMapKey } from '@/conversation/kakaoMap'
import { SearchDefaults } from '@/conversation/searchDefaults'
const auth = useAuthStore()
const filters = reactive({
  region: '',
  city: '',
  category: '',
  themes: '',
  useArea: false,
  latitude: SearchDefaults.CENTER.latitude,
  longitude: SearchDefaults.CENTER.longitude,
  radius: SearchDefaults.RADIUS_METERS,
})
// Server-owned bounds; the range stays disabled until the options contract fills them.
const radiusBounds = reactive({ min: null, max: null })
const radiusLoaded = computed(
  () => Number.isFinite(radiusBounds.min) && Number.isFinite(radiusBounds.max),
)
// How full the gauge is, so the filled part of the bar follows the chosen radius.
const radiusFill = computed(() =>
  radiusLoaded.value
    ? `${((filters.radius - radiusBounds.min) / (radiusBounds.max - radiusBounds.min)) * 100}%`
    : '0%',
)
const mapUnavailable = ref(KakaoMapKey ? '' : '카카오 지도 키가 없어 좌표 보기로 표시합니다.')
const plan = reactive({ startAt: '', endAt: '', transportMode: 'WALK' })
const intent = ref(Intent.AUTO)
const draft = ref('')
const busy = ref(false)
const error = ref('')
const messages = ref([])
// What the place data holds, from the server: the area menus offer only places a search can find.
const areas = ref([])
const cities = computed(
  () => areas.value.find((area) => area.region === filters.region)?.cities || [],
)
// A district belongs to one region; keeping it after the region changes would filter on a pair the data never has.
watch(
  () => filters.region,
  () => {
    filters.city = ''
  },
)
const reply = ref(null)
// The recommendation the user is looking at; LiLi's "첫 번째" refers to this list, never to a new search.
const shown = ref(null)
const conversationId = crypto.randomUUID()
// "여기"라고 말할 때 기준이 되는, 카드에서 고른 장소.
const selectedPlace = ref(null)
// 카카오에서 찾은 기준 위치의 장소 ID. 같은 이름을 다시 말하면 그곳으로 이어서 찾는다.
let kakaoPlaceId = null
// 마지막 추천 작업. 범위와 조건은 서버에 저장되어 있어 번호만 보내면 이어서 찾는다.
let lastJobId = null
// 현재 좌표는 이 화면의 메모리에만 둔다. 저장소에 쓰거나 지도 핀으로 옮기지 않는다.
const here = ref(null)
// 선택지를 골랐을 때 다시 보낼 질문.
let lastQuestion = null
const progress = ref('')
const PositionGuides = Object.freeze({
  [PositionFailure.DENIED]:
    '알겠어, 위치는 쓰지 않을게. 대신 어디를 기준으로 찾을까? "창경궁 근처"나 "종로에서"처럼 장소나 구 이름을 넣어서 말해 줘.',
  [PositionFailure.UNAVAILABLE]:
    '지금 위치를 확인하지 못했어. 어디를 기준으로 찾을까? "창경궁 근처"나 "종로에서"처럼 장소나 구 이름을 넣어서 말해 줘.',
})
const avatar = computed(
  () => EmotionAssets[busy.value ? 'THINKING' : reply.value?.emotion || 'HAPPY'],
)
const places = computed(() => (reply.value?.type === 'PLACES' ? reply.value.items : []))
const partlyConfirmed = computed(() => partlyConfirmedPlaces(reply.value))
// What the next search is limited to, shown by the chat because a range set on the map was easy to miss.
const searchedLocation = ref(null)
const searchScope = computed(() => scopeLabel(filters, searchedLocation.value, areas.value))
// 왼쪽에서 범위를 바꾸면 앞 검색의 범위가 아니라 바꾼 범위를 보인다.
watch(
  () => [scopeLabel(filters, null), filters.useArea && [filters.latitude, filters.longitude]].join(),
  () => {
    searchedLocation.value = null
  },
)
// 위치를 찾지 못해 검색하지 않았으면 앞에서 찾은 범위가 그대로다.
function rememberScope(location) {
  if (!location || location.applied) searchedLocation.value = location || null
}
const UNCONFIRMED_LABEL = '다른 후보 더 보기'
const WITHOUT_BODY_CONDITION_LABEL = '몸 상태는 빼고 찾아보기'
// 다닐 수 있는 곳을 찾아 줄 수 없을 때만 온다.
const accessGuide = computed(() => (busy.value ? null : reply.value?.accessGuide))
const hasUnconfirmed = computed(() => !busy.value && reply.value?.unconfirmed?.items.length > 0)
const followUps = computed(() =>
  busy.value ? [] : [...locationChoices(reply.value?.location, areas.value), ...nextSearchChoices(reply.value)],
)
const applied = computed(() => appliedLabel(reply.value?.location, areas.value))
const plans = computed(() => (reply.value?.type === 'DRAFT' ? reply.value.items : []))
async function send() {
  const text = draft.value.trim()
  if (busy.value || !text) return
  draft.value = ''
  const question = {
    text,
    history: messages.value
      .slice(-20)
      .map((item) => ({ role: item.role, content: item.spoken || item.text })),
    location: {
      selectedPlaceId: selectedPlace.value?.placeId,
      kakaoPlaceId,
      previous: lastJobId && { jobId: lastJobId, use: PreviousUse.CONTEXT },
    },
  }
  const answered = await ask(question, text)
  // 실패했거나 위치를 쓰지 않기로 하면 적은 글을 고쳐서 다시 보낼 수 있게 돌려놓는다.
  if (!answered) draft.value = text
}
// 서버가 준 선택지를 고르면 같은 질문을 위치 정보만 바꿔 다시 보낸다. 범위는 여기서 고를 때만 넓어진다.
function choose(choice) {
  if (busy.value || !lastQuestion) return
  // 전체로 넓히면 화면의 구와 지도 핀 제한도 풀어, 보이는 범위와 찾은 범위가 같게 한다.
  if (choice.use === PreviousUse.WHOLE_REGION) Object.assign(filters, { city: '', useArea: false })
  ask(
    { ...lastQuestion, location: { ...lastQuestion.location, ...choice.location, previous: sameQuestion(choice.use) } },
    choice.label,
    // 카카오가 알려준 지점 이름과 구는 화면에만 보이고, 다음 대화에는 사용자가 말한 이름만 보낸다.
    choice.location.kakaoPlaceId ? reply.value.location.kakaoAnchor.name : choice.label,
  )
}
// 몸 상태를 뺀 나머지 바람은 서버가 안내할 때 남겨 두었다.
function searchWithoutBodyCondition() {
  if (busy.value || !lastQuestion) return
  const previous = { jobId: lastJobId, use: PreviousUse.WITHOUT_BODY_CONDITION }
  ask(
    { ...lastQuestion, text: WITHOUT_BODY_CONDITION_LABEL, location: { ...lastQuestion.location, previous } },
    WITHOUT_BODY_CONDITION_LABEL,
  )
}
// 이미 받아 둔 장소를 보여 주기만 한다. 서버에 다시 묻지 않는다.
function showUnconfirmed() {
  // 같은 장소가 두 구역에 나오지 않게, 확인 안 된 곳을 모두 볼 때는 "조건이 딱 확인되지는 않은 곳" 구역을 접는다.
  const { unconfirmed, ...before } = reply.value
  messages.value.push(
    { role: 'USER', text: UNCONFIRMED_LABEL },
    { role: 'ASSISTANT', text: unconfirmed.line.text },
  )
  reply.value = {
    ...before,
    partlyConfirmed: null,
    items: unconfirmed.items,
    placeNotes: unconfirmed.placeNotes,
    emotion: unconfirmed.line.emotion,
  }
  shown.value = displayedResult(lastJobId, unconfirmed.items)
}
// 같은 질문을 위치만 바꿔 다시 보낼 때. 서버가 말을 다시 분석하지 않는다.
function sameQuestion(use = PreviousUse.REPEAT) {
  return { jobId: lastJobId, use }
}
// said는 화면에 보일 사용자의 말, spoken은 다음 대화에 보낼 말이다. 추천이나 안내가 끝까지 나왔으면 true를 돌려준다.
async function ask(question, said, spoken = said) {
  if (!auth.accessToken) {
    error.value = '로그인 후 여행 메이트와 이야기할 수 있어요.'
    return false
  }
  error.value = ''
  busy.value = true
  startTurn()
  messages.value.push({ role: 'USER', text: said, spoken })
  const answerStart = messages.value.length
  lastQuestion = question
  try {
    const answer = await requestTurn(question)
    if (answer?.location?.status !== LocationStatus.NEED_LOCATION) return answer !== null
    progress.value = '위치를 써도 되는지 기다리고 있어요'
    const { current, failure } = await currentPosition()
    if (failure) {
      messages.value.push({ role: 'ASSISTANT', text: PositionGuides[failure] })
      return false
    }
    here.value = current
    question.location = { ...question.location, current, previous: sameQuestion() }
    // 같은 질문을 다시 보내므로 위치를 묻던 말은 지운다.
    messages.value.splice(answerStart)
    return (await requestTurn(question)) !== null
  } catch (failure) {
    // 실패한 턴은 화면에서 지워, 입력창에 돌려놓은 글을 그대로 다시 보낼 수 있게 한다.
    messages.value.splice(answerStart - 1)
    error.value =
      failure.response?.data?.message || failure.message || '요청을 완료하지 못했습니다.'
    return false
  } finally {
    progress.value = ''
    busy.value = false
  }
}
// 한 번 보내고 마지막 응답을 돌려준다. 추천이면 카드와 설명이 끝날 때까지 기다린다.
async function requestTurn(question) {
  progress.value = '질문을 읽고 있어요'
  // 스트리밍 중 LiLi 말풍선. 최종 응답이 오면 검증된 대사로 바꾼다.
  let live = null
  const bounds = radiusLoaded.value ? radiusBounds : null
  try {
    const result = await conversationTurnStream(
      {
        message: question.text,
        history: question.history,
        filters: searchContext(filters, bounds),
        intentHint: intent.value,
        plan: planningRequest(filters, plan, bounds),
        conversationId,
        displayed: shown.value,
        location: searchLocation(question.location),
      },
      {
        accessToken: auth.accessToken,
        onMessage: (visible) => {
          if (live) {
            live.text = visible
            return
          }
          messages.value.push({ role: 'ASSISTANT', text: visible, streaming: true })
          live = messages.value[messages.value.length - 1]
          reached(TurnMilestone.FIRST_LINE)
        },
      },
    )
    removeLiveBubble(live)
    showReply(result)
    if (!live) reached(TurnMilestone.FIRST_LINE)
    if (result.messageSource === 'SERVER_FALLBACK' && !SelfExplainedTerminations.has(result.termination))
      error.value = '서버 대체 응답입니다. 모델 설명은 생성되지 않았습니다.'
    if (result.type !== ReplyType.RECOMMENDATION_JOB) return result
    const recommended = await followRecommendation(result.data.jobId)
    reached(TurnMilestone.DONE)
    return recommended
  } catch (failure) {
    removeLiveBubble(live)
    throw failure
  }
}
// 스트리밍으로 채우던 말풍선을 지운다. 최종 대사는 showReply가 검증된 응답으로 다시 그린다.
function removeLiveBubble(live) {
  const index = messages.value.indexOf(live)
  if (index >= 0) messages.value.splice(index, 1)
}
function showReply(result, resultId = null) {
  const cuts = dialogueCuts(result)
  cuts.forEach((cut, index) =>
    messages.value.push({
      role: 'ASSISTANT',
      text: cut.text,
      // 카드의 사실 문장에 인용이 붙어 있으면 말풍선에 되풀이하지 않는다.
      citations: index === cuts.length - 1 && !result.placeNotes?.length ? result.citations : [],
    }),
  )
  holdReply(result, resultId)
}
// 말은 이미 했으므로 카드와 새 구역만 채운다. "확인된 곳이 없어"만은 새 구역까지 말하는 한 문장으로 바꾼다.
function completeReply(result, resultId) {
  messages.value.at(-1).text = dialogueCuts(result).at(-1).text
  holdReply(result, resultId)
}
function holdReply(result, resultId) {
  reply.value = result
  kakaoPlaceId = result.location?.kakaoAnchor?.placeId || kakaoPlaceId
  if (result.type === ReplyType.PLACES)
    shown.value = displayedResult(resultId || result.primaryResultId, [
      ...result.items,
      ...partlyConfirmedPlaces(result),
    ])
}
// The cards arrive while LiLi is still explaining them; her words follow when the job ends.
function showCards(preview, resultId) {
  reply.value = { type: preview.type, items: preview.items, location: preview.location }
  rememberScope(preview.location)
  if (preview.type === ReplyType.PLACES) shown.value = displayedResult(resultId, preview.items)
  reached(TurnMilestone.CARDS)
}
// LiLi's first line is already on screen; the cards come after the search and her explanation after that.
async function followRecommendation(jobId) {
  progress.value = '장소를 찾고 조건에 맞는지 확인하고 있어요'
  let confirmedShown = false
  const { result, error: stopped } = await followJob(() => recommendationJob(jobId), {
    onCards: (preview) => {
      showCards(preview, jobId)
      progress.value = '추천 이유를 정리하고 있어요'
    },
    onConfirmed: (answer) => {
      showRecommendation(answer, jobId, showReply)
      confirmedShown = true
      progress.value = '조건이 딱 확인되지는 않아도 볼 만한 곳을 찾고 있어요'
    },
  })
  if (!result) {
    error.value = stopped
    return null
  }
  showRecommendation(result, jobId, confirmedShown ? completeReply : showReply)
  return result
}
function showRecommendation(result, jobId, show) {
  const cardsShown = places.value.length > 0
  lastJobId = jobId
  show(validateReply(result, EmotionTags), jobId)
  rememberScope(result.location)
  if (!cardsShown && result.items.length) reached(TurnMilestone.CARDS)
}
// Moving the pin changes only the basis; the range limit stays as the user set it. A map click used to turn it on,
// and a search for 종로 then returned only places around a pin left in 송파.
function movePin(position) {
  filters.latitude = position.latitude
  filters.longitude = position.longitude
  clearRoute()
}
// 핀에서 고른 장소까지의 경로. 시간은 카카오가 계산한 값이고 LiLi가 추정하지 않는다.
const routePath = ref([])
const routeSummary = ref('')
let routeRequest = 0
function clearRoute() {
  routeRequest += 1
  routePath.value = []
  routeSummary.value = ''
}
async function showRoute(place) {
  const requestId = ++routeRequest
  const origin = { latitude: Number(filters.latitude), longitude: Number(filters.longitude) }
  const destination = { latitude: place.latitude, longitude: place.longitude }
  routeSummary.value = `${place.name}까지 경로를 찾는 중…`
  const [walkway, transport] = await Promise.allSettled([
    fetchWalkwayRoute(origin, destination),
    fetchTransportRoute(origin, destination),
  ])
  // 다른 마커를 이미 눌렀다면 늦게 온 응답으로 지도를 덮어쓰지 않는다.
  if (requestId !== routeRequest) return
  ;[walkway, transport]
    .filter((result) => result.status === 'rejected')
    .forEach((result) => console.warn('[route]', routeFailureText(result.reason), result.reason))
  const walk = walkway.status === 'fulfilled' ? walkway.value : null
  routePath.value = walk?.status === 'OK' ? walkwayPath(walk) : []
  routeSummary.value = `${place.name}까지 ${walkwaySummary(walkway)} · ${transportSummary(transport)}`
}
// 조회 실패와 "카카오가 경로를 못 찾음"을 다른 문구로 보인다. 실패를 경로 없음으로 보이면 장애를 놓친다.
function walkwaySummary(result) {
  if (result.status === 'rejected') return `도보 조회 실패: ${routeFailureText(result.reason)}`
  const walk = result.value
  if (walk.status !== 'OK') return `도보 경로 없음 (${walk.status})`
  return `도보 ${walk.durationMinutes}분 · ${(walk.distanceMeters / 1000).toFixed(1)}km`
}
function transportSummary(result) {
  if (result.status === 'rejected') return `대중교통 조회 실패: ${routeFailureText(result.reason)}`
  const minutes = fastestTransportMinutes(result.value)
  return minutes === null ? `대중교통 경로 없음 (${result.value.status})` : `대중교통 ${minutes}분`
}
watch(places, clearRoute)
// 이번에 한 말을 화면 맨 위에 두어 그 답과 카드가 함께 보이게 한다. 앞 말풍선이 반쯤 잘려 남지도 않는다.
const chatArea = ref(null)
watch([() => messages.value.length, progress], async () => {
  await nextTick()
  const lines = (selector) => [...(chatArea.value?.querySelectorAll(selector) || [])]
  lines('.bubble.user').at(-1)?.scrollIntoView({ block: 'start' })
  lines('.bubble, .turn-progress').at(-1)?.scrollIntoView({ block: 'nearest' })
})
function toggleSelected(place) {
  selectedPlace.value = selectedPlace.value?.placeId === place.placeId ? null : place
}
function checkJob() {
  if (!reply.value?.data?.jobId || busy.value) return
  intent.value = Intent.PLAN
  draft.value = `작업 ${reply.value.data.jobId}의 현재 상태와 완성된 초안을 확인해줘.`
  send()
}
async function loadOptions() {
  try {
    const options = await conversationOptions()
    const known = new Set(Object.values(Intent))
    if (
      options.intents?.length !== known.size ||
      !options.intents.every((value) => known.has(value))
    )
      throw new Error('intent mismatch')
    areas.value = options.catalog?.areas || []
    Object.assign(radiusBounds, options.radiusMeters)
  } catch {
    error.value = '서버의 메타데이터 계약을 불러오지 못했습니다.'
  }
}
onMounted(loadOptions)
</script>
<template>
  <main class="travel-shell">
    <header class="trip-header">
      <div>
        <span class="eyebrow">YOUR TRAVEL COMPANION</span>
        <h1>TravelMate <span>with LiLi</span></h1>
        <p>가고 싶은 곳부터, 오늘의 이야기까지.</p>
      </div>
      <RouterLink v-if="!auth.accessToken" to="/login" class="sign-in">로그인 →</RouterLink
      ><span v-else class="connected">텍스트 대화</span>
    </header>
    <div class="travel-grid">
      <aside class="search-panel">
        <h2>어디로 떠나볼까요?</h2>
        <p class="muted">지역과 범위를 정하고, 원하는 분위기를 말해 보세요.</p>
        <div class="field-row">
          <label
            >지역<select v-model="filters.region">
              <option value="">전체</option>
              <option
                v-for="area in areas"
                :key="area.region"
                :value="area.region"
                :disabled="!area.available"
              >
                {{ area.available ? area.region : `${area.region} (자료 없음)` }}
              </option>
            </select></label
          ><label
            >구·군<select v-model="filters.city" :disabled="!cities.length">
              <option value="">전체</option>
              <option v-for="city in cities" :key="city" :value="city">{{ districtLabel(city) }}</option>
            </select></label
          >
        </div>
        <label
          >찾는 장소·분위기 <small>힌트 · 쉼표로 구분</small
          ><input v-model="filters.themes" placeholder="궁궐, 공원, 조용한 산책"
        /></label>
        <label class="toggle"
          ><input v-model="filters.useArea" type="checkbox" /> 기준 위치와 반경으로 제한</label
        >
        <p class="pin-position">
          기준 위치 {{ Number(filters.latitude).toFixed(5) }},
          {{ Number(filters.longitude).toFixed(5) }}
          <small>지도를 눌러 핀을 옮겨요</small>
        </p>
        <label class="gauge"
          >여행 범위 <b>{{ filters.radius.toLocaleString() }}m</b
          ><input
            v-model.number="filters.radius"
            type="range"
            :min="radiusBounds.min"
            :max="radiusBounds.max"
            :step="SearchDefaults.RADIUS_STEP_METERS"
            :disabled="!radiusLoaded"
            :style="{ '--fill': radiusFill }"
          /><span v-if="radiusLoaded" class="gauge-ends"
            ><small>{{ radiusBounds.min.toLocaleString() }}m</small
            ><small>{{ radiusBounds.max.toLocaleString() }}m</small></span
          ></label
        >
        <KakaoRangeMap
          v-if="!mapUnavailable"
          :latitude="Number(filters.latitude)"
          :longitude="Number(filters.longitude)"
          :radius="filters.radius"
          :places="places"
          :route-path="routePath"
          @unavailable="(reason) => (mapUnavailable = reason)"
          @select="movePin"
          @place-click="showRoute"
        />
        <small v-if="!mapUnavailable && routeSummary" class="route-summary">{{ routeSummary }}</small>
        <small v-else class="muted">{{ mapUnavailable }}</small>
        <RangeMap
          v-if="mapUnavailable"
          :latitude="Number(filters.latitude)"
          :longitude="Number(filters.longitude)"
          :radius="filters.radius"
          :places="places"
          @select="movePin"
        />
        <details>
          <summary>일정 조건 입력</summary>
          <label>시작<input v-model="plan.startAt" type="datetime-local" /></label
          ><label>종료<input v-model="plan.endAt" type="datetime-local" /></label
          ><label
            >이동<select v-model="plan.transportMode">
              <option value="WALK">도보</option>
            </select></label
          ><small
            >초안은 체류시간 등을 검사합니다. 실제 이동시간·운영시간은 별도 확인이 필요해요.</small
          >
        </details>
      </aside>
      <section class="conversation-panel">
        <div class="character-scene">
          <div class="sky-note">New places,<br />new stories.</div>
          <img :src="avatar.url" :alt="'LiLi · ' + avatar.visual_description" />
          <div class="character-caption">
            <b>여행 메이트 LiLi</b
            ><span>{{ busy ? '검색 근거와 질문을 확인하고 있어요…' : avatar.usage }}</span>
          </div>
        </div>
        <div class="chat-column">
          <div ref="chatArea" class="chat-area" aria-live="polite">
            <p v-if="!messages.length" class="welcome">
              안녕! 원하는 여행지나 조건을 알려줘요.<br />추천 이유와 확인한 원문을 함께
              보여드릴게요.
            </p>
            <article
              v-for="(item, index) in messages"
              :key="index"
              :class="['bubble', item.role.toLowerCase()]"
            >
              <p :class="{ streaming: item.streaming }">{{ item.text }}</p>
              <details v-if="item.citations?.length">
                <summary>판단 근거 {{ item.citations.length }}개</summary>
                <blockquote
                  v-for="citation in item.citations"
                  :key="citation.evidenceId + citation.quote"
                >
                  {{ plainText(citation.quote) }}
                </blockquote>
              </details>
            </article>
            <p v-if="progress" class="turn-progress" role="status">{{ progress }}<i /><i /><i /></p>
          </div>
          <div v-if="followUps.length" class="follow-ups">
            <button
              v-for="choice in followUps"
              :key="choice.label"
              type="button"
              @click="choose(choice)"
            >
              {{ choice.label }}
            </button>
          </div>
          <div v-if="accessGuide" class="follow-ups">
            <a :href="accessGuide.url" target="_blank" rel="noopener noreferrer">{{ accessGuide.label }} ↗</a>
            <button v-if="accessGuide.canIgnoreBodyCondition" type="button" @click="searchWithoutBodyCondition">
              {{ WITHOUT_BODY_CONDITION_LABEL }}
            </button>
          </div>
          <p v-if="places.length && applied" class="applied-range">⌖ {{ applied }}</p>
          <div v-if="places.length" class="result-strip">
            <PlaceCard
              v-for="place in places"
              :key="place.placeId"
              :place="place"
              :location="reply.location"
              :here="here"
              :lines="placeNoteLines(reply, place.placeId)"
              :selected="selectedPlace?.placeId === place.placeId"
              @pick="toggleSelected"
            />
          </div>
          <section
            v-if="partlyConfirmed.length"
            class="partly-confirmed"
            aria-labelledby="partly-confirmed-title"
          >
            <h3 id="partly-confirmed-title">조건이 딱 확인되지는 않은 곳</h3>
            <p v-if="reply.partlyConfirmed.line" class="partly-confirmed-line">{{ reply.partlyConfirmed.line.text }}</p>
            <p class="partly-confirmed-guide">‘확실하지 않음’은 비슷한 글은 있지만 딱 맞는지 모르는 조건이고, ‘못 찾음’은 뚜렷한 근거를 못 찾은 조건이야.</p>
            <div class="result-strip">
              <PlaceCard
                v-for="place in partlyConfirmed"
                :key="place.placeId"
                :place="place"
                :location="reply.location"
                :here="here"
                :lines="placeNoteLines(reply.partlyConfirmed, place.placeId)"
                :selected="selectedPlace?.placeId === place.placeId"
                @pick="toggleSelected"
              />
            </div>
          </section>
          <div v-if="hasUnconfirmed" class="follow-ups">
            <button type="button" @click="showUnconfirmed">{{ UNCONFIRMED_LABEL }}</button>
          </div>
          <div v-for="itinerary in plans" :key="itinerary.planId" class="itinerary">
            <h3>{{ itinerary.title }}</h3>
            <ol>
              <li v-for="pin in itinerary.pins" :key="pin.placeId">
                {{ pin.name }} · {{ pin.stayMinutes }}분
                <p v-if="pin.explanation">{{ pin.explanation }}</p>
              </li>
            </ol>
            <p v-for="warning in itinerary.warnings" :key="warning">{{ warning }}</p>
          </div>
          <p v-if="reply?.type === 'PLANNING_JOB'" class="job-status">
            작업 {{ reply.data.jobId }} · {{ reply.data.status }}<br />
            <button type="button" :disabled="busy" @click="checkJob">작업 상태 확인</button>
          </p>
          <p v-if="error" role="alert" class="error">{{ error }}</p>
          <form @submit.prevent="send" class="composer">
            <p class="search-scope" :class="{ limited: filters.useArea }">
              <span>찾는 범위 · {{ searchScope }}</span>
              <button v-if="filters.useArea" type="button" @click="filters.useArea = false">
                반경 제한 끄기
              </button>
            </p>
            <p v-if="selectedPlace" class="search-scope">
              <span>고른 장소 · {{ selectedPlace.name }} ("여기서 1km 안"처럼 말할 수 있어요)</span>
              <button type="button" @click="selectedPlace = null">해제</button>
            </p>
            <div class="intent-buttons">
              <button
                v-for="option in IntentOptions"
                :key="option.value"
                type="button"
                :class="{ selected: intent === option.value }"
                :aria-pressed="intent === option.value"
                @click="intent = option.value"
              >
                {{ option.icon }} {{ option.label }}
              </button>
            </div>
            <div class="send-row">
              <textarea
                v-model="draft"
                maxlength="4000"
                placeholder="가고 싶은 곳, 궁금한 점을 적어주세요…"
                rows="2"
                :disabled="busy"
              /><button :disabled="busy || !draft.trim()" aria-label="메시지 전송">
                {{ busy ? '…' : '↗' }}
              </button>
            </div>
            <small>버튼은 고르지 않아도 돼요.</small>
          </form>
        </div>
      </section>
    </div>
  </main>
</template>
<style scoped>
.travel-shell {
  max-width: 1400px;
  margin: auto;
  padding: 28px 32px 40px;
  color: #244064;
  font-family: 'Pretendard', 'Noto Sans KR', sans-serif;
  background: #f8f7f2;
  min-height: 100vh;
}
.trip-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 26px;
}
.eyebrow {
  letter-spacing: 3px;
  font-size: 10px;
  color: #7695b0;
}
h1 {
  font-family: Georgia, serif;
  font-style: italic;
  font-size: 42px;
  color: #1976c9;
  margin: 5px 0;
}
h1 span {
  font: 14px sans-serif;
  color: #7896ad;
}
h2 {
  font-size: 21px;
  font-weight: 750;
}
.route-summary {
  display: block;
  margin-top: 6px;
  color: #24465d;
  font-weight: 600;
}
.trip-header p,
.muted {
  font-size: 13px;
  color: #7b8d9b;
}
.sign-in,
.connected {
  font-size: 12px;
  padding: 10px 17px;
  border-radius: 20px;
  background: #e5f2ff;
  text-decoration: none;
}
.travel-grid {
  display: grid;
  grid-template-columns: minmax(300px, 380px) minmax(0, 1fr);
  gap: 26px;
  /* Each panel keeps its own height: opening the plan conditions must not stretch the chat. */
  align-items: start;
}
.search-panel,
.conversation-panel {
  background: white;
  border: 1px solid #e6eceb;
  border-radius: 26px;
  box-shadow: 0 10px 28px #25699a09;
}
.search-panel {
  padding: 24px;
}
.field-row {
  display: flex;
  gap: 10px;
}
.field-row label {
  flex: 1;
  min-width: 0;
}
label {
  display: block;
  font-size: 12px;
  margin: 14px 0;
  color: #53718b;
}
input:not([type='range']):not([type='checkbox']),
select,
textarea {
  width: 100%;
  border: 1px solid #dce6eb;
  border-radius: 12px;
  padding: 10px 11px;
  background: #fcfdfd;
  color: #244064;
  font: 14px inherit;
  margin-top: 5px;
}
input[type='range'] {
  display: block;
  width: 100%;
  accent-color: #2b8ad0;
  margin-top: 12px;
}
.toggle {
  display: flex;
  align-items: center;
  gap: 7px;
}
label b {
  float: right;
}
small {
  font-size: 10px;
  color: #8a9aa7;
}
details {
  font-size: 12px;
  margin-top: 15px;
}
summary {
  cursor: pointer;
}
.conversation-panel {
  display: grid;
  grid-template-columns: minmax(240px, 38%) minmax(0, 1fr);
  /* hidden이면 이 칸이 스크롤 기준이 되어 캐릭터가 화면을 따라오지 못한다. */
  overflow: clip;
  min-height: 760px;
}
.chat-column {
  display: flex;
  flex-direction: column;
  min-height: 0;
  min-width: 0;
  border-left: 1px solid #edf1f2;
}
.pin-position {
  margin: 4px 0 8px;
  font-size: 13px;
  color: #4b6475;
}
.pin-position small {
  display: block;
  color: #7b92a2;
}
.gauge input[type='range'] {
  width: 100%;
  accent-color: #2f7fd8;
  background: linear-gradient(to right, #2f7fd8 var(--fill), #dbe7f3 var(--fill));
  border-radius: 999px;
  height: 8px;
}
.gauge-ends {
  display: flex;
  justify-content: space-between;
  color: #7b92a2;
}
.character-scene {
  /* 대화가 길어져도 캐릭터는 늘어나지 않고 화면에 남는다. */
  height: min(760px, 100vh);
  position: sticky;
  top: 0;
  overflow: hidden;
  background:
    radial-gradient(ellipse at 80% 10%, #fff6da 0%, transparent 40%),
    linear-gradient(130deg, #a5d6f3, #e6f4fa 60%, #dcebdc);
}
.character-scene:after {
  content: '';
  position: absolute;
  bottom: -80px;
  left: -10%;
  width: 120%;
  height: 140px;
  border-radius: 50%;
  background: #5fbdc32b;
}
.character-scene img {
  position: absolute;
  left: 0;
  bottom: 0;
  width: 100%;
  height: 94%;
  object-fit: contain;
  object-position: center bottom;
}
.sky-note {
  font:
    italic 22px/1.4 Georgia,
    serif;
  transform: rotate(-6deg);
  position: absolute;
  left: 26px;
  top: 28px;
  color: #387fbe;
}
.character-caption {
  position: absolute;
  bottom: 16px;
  left: 20px;
  z-index: 1;
  background: #fffffff0;
  border-radius: 16px;
  padding: 12px 17px;
  display: flex;
  flex-direction: column;
  font-size: 13px;
  box-shadow: 0 4px 20px #4b809c14;
}
.character-caption span {
  font-size: 11px;
  margin-top: 4px;
  color: #7b92a2;
}
.chat-area {
  padding: 18px 22px;
  flex: 1 0 auto;
  display: flex;
  flex-direction: column;
  gap: 13px;
}
.welcome {
  color: #5f7d93;
  font-size: 14px;
  line-height: 1.8;
}
/* 말풍선 사이 간격(13px)보다 좁아야 앞 말풍선이 보이지 않는다. */
.bubble,
.turn-progress {
  scroll-margin: 12px;
}
.bubble {
  padding: 13px 16px;
  border-radius: 18px;
  max-width: 90%;
  font-size: 14px;
  line-height: 1.7;
  white-space: pre-wrap;
}
.bubble p {
  margin: 0;
}
/* LiLi가 아직 쓰는 중인 말풍선: 끝에 깜박이는 커서를 붙여 진행 중임을 보여 준다. */
.bubble p.streaming::after {
  content: '▍';
  margin-left: 2px;
  animation: caret-blink 1s steps(2, start) infinite;
}
@keyframes caret-blink {
  to {
    visibility: hidden;
  }
}
.assistant {
  background: #f4f8fa;
  align-self: flex-start;
}
.user {
  background: #258ce5;
  color: white;
  align-self: flex-end;
}
.bubble blockquote {
  font-size: 12px;
  border-left: 2px solid #83afd3;
  padding-left: 9px;
  margin: 8px 0;
}
.bubble small {
  display: block;
  overflow-wrap: anywhere;
}
.composer {
  padding: 16px 22px 20px;
  margin-top: auto;
  flex-shrink: 0;
  border-top: 1px solid #edf1f2;
}
.search-scope {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin: 0 0 10px;
  padding: 7px 12px;
  border-radius: 12px;
  background: #f3f7f9;
  color: #537390;
  font-size: 12px;
}
.search-scope.limited {
  background: #fff4e0;
  color: #8a5a00;
}
.search-scope button {
  border: 1px solid currentColor;
  border-radius: 10px;
  background: white;
  color: inherit;
  font-size: 11px;
  padding: 4px 9px;
  flex-shrink: 0;
}
.intent-buttons {
  display: flex;
  gap: 7px;
  flex-wrap: wrap;
}
.intent-buttons button {
  border: 1px solid #e0ebf1;
  border-radius: 12px;
  background: white;
  font-size: 11px;
  padding: 8px 12px;
  color: #537390;
}
.intent-buttons .selected {
  background: #e8f4ff;
  border-color: #86b9e4;
  color: #156caf;
}
.send-row {
  display: flex;
  align-items: center;
  gap: 9px;
}
.send-row textarea {
  resize: none;
  font-size: 14px;
}
.send-row button {
  border: 0;
  border-radius: 50%;
  background: #248ae2;
  color: white;
  font-size: 25px;
  width: 43px;
  height: 43px;
  flex-shrink: 0;
}
.send-row button:disabled {
  opacity: 0.5;
}
.result-strip {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  gap: 12px;
  padding: 10px 22px 20px;
}
.partly-confirmed {
  margin: 0 22px 20px;
  border-top: 1px dashed #b8c9d4;
}
.partly-confirmed h3 {
  margin: 12px 0 0;
  font-size: 14px;
  color: #6b7f8c;
}
.partly-confirmed p {
  margin: 6px 0 0;
  font-size: 13px;
}
.partly-confirmed .partly-confirmed-guide {
  font-size: 11px;
  color: #6b7f8c;
}
.partly-confirmed .result-strip {
  padding: 10px 0 0;
}
.applied-range {
  margin: 8px 22px 0;
  font-size: 14px;
  font-weight: 700;
  color: #24465d;
}
.follow-ups {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 22px;
}
.follow-ups a,
.follow-ups button {
  border: 1px solid #86b9e4;
  border-radius: 14px;
  padding: 7px 13px;
  background: #e8f4ff;
  color: #156caf;
  font-size: 13px;
}
.turn-progress {
  margin: 0;
  font-size: 13px;
  color: #5f7d93;
}
.turn-progress i {
  display: inline-block;
  width: 5px;
  height: 5px;
  margin-left: 4px;
  border-radius: 50%;
  background: currentColor;
  animation: caret-blink 1s steps(2, start) infinite;
}
.turn-progress i:nth-of-type(2) {
  animation-delay: 0.2s;
}
.turn-progress i:nth-of-type(3) {
  animation-delay: 0.4s;
}
.error,
.job-status,
.itinerary {
  margin: 10px 22px;
  padding: 12px;
  border-radius: 12px;
  background: #fff5e8;
  font-size: 12px;
}
.error {
  color: #b14134;
  background: #fff1ed;
}
.itinerary h3 {
  font-size: 16px;
}
@media (max-width: 800px) {
  .travel-shell {
    padding: 18px 12px;
  }
  .travel-grid {
    grid-template-columns: 1fr;
    gap: 16px;
  }
  .search-panel {
    padding: 18px;
  }
  .conversation-panel {
    display: block;
    /* 옆으로 넘기는 카드 줄이 화면보다 넓게 밀어내지 않게 한다. */
    min-width: 0;
  }
  /* 말풍선이 캐릭터와 겹치지 않게 캐릭터를 대화 위에 따로 둔다. */
  .character-scene {
    position: relative;
    height: 250px;
  }
  .character-scene img {
    top: 0;
    bottom: auto;
    height: 480px;
    object-position: center top;
  }
  .character-caption {
    display: none;
  }
  .chat-column {
    border-left: 0;
  }
  .result-strip {
    flex-wrap: nowrap;
    overflow-x: auto;
  }
  h1 {
    font-size: 34px;
  }
  .sky-note {
    font-size: 25px;
  }
  .trip-header {
    margin-bottom: 16px;
  }
}
</style>
