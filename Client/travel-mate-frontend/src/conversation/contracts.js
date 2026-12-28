export const Intent = Object.freeze({
  AUTO: 'AUTO',
  CONVERSATION: 'CONVERSATION',
  RECOMMENDATION: 'RECOMMENDATION',
  PLAN: 'PLAN',
})
export const IntentOptions = Object.freeze([
  { value: Intent.AUTO, label: '자동 판단', icon: '✨' },
  { value: Intent.RECOMMENDATION, label: '후보 추천', icon: '📍' },
  { value: Intent.PLAN, label: '일정 만들기', icon: '🗓' },
  { value: Intent.CONVERSATION, label: '대화', icon: '💬' },
])

// radiusBounds is the server's { min, max } from /api/v1/conversation/options; the client keeps no copy.
export function searchContext(filters, radiusBounds) {
  const latitude = Number(filters.latitude)
  const longitude = Number(filters.longitude)
  const radius = Number(filters.radius)
  if (filters.useArea && !radiusBounds) {
    throw new Error('서버의 반경 범위를 불러온 뒤 다시 시도해 주세요.')
  }
  if (
    filters.useArea &&
    (!Number.isFinite(latitude) ||
      !Number.isFinite(longitude) ||
      latitude < -90 ||
      latitude > 90 ||
      longitude < -180 ||
      longitude > 180 ||
      !Number.isFinite(radius) ||
      radius < radiusBounds.min ||
      radius > radiusBounds.max)
  ) {
    throw new Error(
      `위도·경도와 반경 ${radiusBounds.min.toLocaleString()}~${radiusBounds.max.toLocaleString()}m를 확인해 주세요.`,
    )
  }
  return {
    region: filters.region.trim() || null,
    city: filters.city.trim() || null,
    category: filters.category || null,
    excludePlaceIds: [],
    area: filters.useArea
      ? { type: 'CIRCLE', center: { lat: latitude, lon: longitude }, radiusMeters: radius }
      : null,
    themes: filters.themes
      .split(',')
      .map((value) => value.trim())
      .filter(Boolean),
  }
}

export function planningRequest(filters, settings, radiusBounds) {
  if (!settings.startAt || !settings.endAt) return null
  const context = searchContext(filters, radiusBounds)
  if (!context.area) throw new Error('일정 생성을 위해 기준 핀과 반경을 설정해 주세요.')
  const startAt = new Date(settings.startAt)
  const endAt = new Date(settings.endAt)
  if (!Number.isFinite(startAt.getTime()) || !Number.isFinite(endAt.getTime()) || startAt >= endAt)
    throw new Error('일정 시작·종료 시간을 확인해 주세요.')
  return {
    inputMethod: 'TEXT',
    requiredStops: [],
    context: {
      area: { ...context.area, regionId: null },
      origin: {
        coordinate: context.area.center,
        label: '선택한 기준 핀',
        source: 'SELECTED_POINT',
      },
      destination: null,
      startAt: startAt.toISOString(),
      endAt: endAt.toISOString(),
      transportMode: settings.transportMode,
      objective: 'DURATION',
      preferences: {
        themes: context.themes,
        avoid: [],
        pace: 'RELAXED',
        partySize: 1,
        budgetKrw: null,
      },
      categoryRequirements: [],
      additionalRequest: null,
      unknownHoursPolicy: 'ALLOW_WITH_WARNING',
    },
  }
}

export function validateReply(reply, emotions) {
  if (
    !reply ||
    typeof reply.message !== 'string' ||
    !reply.message.trim() ||
    !Array.isArray(reply.items) ||
    !Array.isArray(reply.citations) ||
    !emotions.has(reply.emotion) ||
    !Object.values(Intent).includes(reply.intent) ||
    reply.intent === Intent.AUTO
  ) {
    throw new Error('서버 응답 계약이 맞지 않습니다. 이전 서버 버전이 아닌지 확인해 주세요.')
  }
  return reply
}

// places.city stores districts short (종로, 중). The value sent to the server stays the stored form.
// shortcut: 서울에는 구만 있다. 시·군이 있는 지역을 넣으면 접미사도 함께 받는다.
export function districtLabel(city) {
  if (!city || (city.length > 1 && /[시군구]$/.test(city))) return city
  return `${city}구`
}

export function areaLabel(place) {
  return [place.region, districtLabel(place.city)].filter(Boolean).join(' ')
}

// 말로 정한 구에는 시·도가 없다. 지역 목록에서 그 구가 있는 시·도를 찾고, 여러 곳에 있으면 구만 보인다.
function areaOf(city, areas) {
  const found = areas.filter((area) => area.cities?.includes(city))
  return areaLabel({ region: found.length === 1 ? found[0].region : '', city })
}

// A running recommendation job carries the searched cards before LiLi's words; anything else is ignored.
export function cardPreview(job) {
  const preview = job?.preview
  if (job?.status !== JobStatus.RUNNING || !preview) return null
  if (typeof preview.type !== 'string' || !Array.isArray(preview.items) || !preview.items.length) return null
  return preview
}

// "조건이 딱 확인되지는 않은 곳"만 빠진 답. 그 구역이 아직 준비되지 않았을 때만 온다.
export function confirmedAnswer(job) {
  return job?.status === JobStatus.RUNNING ? (job.preview?.answer ?? null) : null
}

export const ReplyType = Object.freeze({
  PLACES: 'PLACES',
  RECOMMENDATION_JOB: 'RECOMMENDATION_JOB',
})
export const JobStatus = Object.freeze({
  QUEUED: 'QUEUED',
  RUNNING: 'RUNNING',
  SUCCEEDED: 'SUCCEEDED',
  FAILED: 'FAILED',
})
// 리리의 말이 멈춘 까닭을 이미 알려 주므로 오류 안내를 덧붙이지 않는다.
export const SelfExplainedTerminations = Object.freeze(new Set(['DAILY_LIMIT', 'CREDIT_EXHAUSTED']))
export const TerminalJobStatuses = Object.freeze(new Set([JobStatus.SUCCEEDED, JobStatus.FAILED]))
export const MAX_DISPLAYED_PLACES = 20

// The list the user is looking at, in screen order. LiLi's "첫 번째" is position 1 of exactly this list,
// so it is sent as shown; a list longer than the server accepts is not truncated into a different order.
export function displayedResult(resultId, places) {
  if (!resultId || !Array.isArray(places) || !places.length || places.length > MAX_DISPLAYED_PLACES)
    return null
  return { resultId, placeIds: places.map((place) => place.placeId) }
}

// "조건이 딱 확인되지는 않은 곳". 서버에서 이 구역을 껐거나 넣을 곳이 없으면 빈 목록이다.
export function partlyConfirmedPlaces(reply) {
  return reply?.partlyConfirmed?.items ?? []
}

// 장소에 관한 사실 문장은 LiLi의 말풍선이 아니라 그 장소의 카드에 붙는다.
export function placeNoteLines(reply, placeId) {
  const notes = Array.isArray(reply?.placeNotes) ? reply.placeNotes : []
  return notes.find((note) => note.placeId === placeId)?.lines ?? []
}

// One bubble per visual-novel cut; older replies without cuts fall back to the single message.
export function dialogueCuts(reply) {
  return Array.isArray(reply.dialogue) && reply.dialogue.length
    ? reply.dialogue
    : [{ text: reply.message, emotion: reply.emotion }]
}

export const LocationStatus = Object.freeze({
  OK: 'OK',
  NEED_LOCATION: 'NEED_LOCATION',
})
export const LocationType = Object.freeze({
  CURRENT_LOCATION: 'CURRENT_LOCATION',
  ADMIN_AREA: 'ADMIN_AREA',
})

// 앞 추천을 어떻게 이어 쓸지. 서버의 PreviousUse와 같다.
export const PreviousUse = Object.freeze({
  CONTEXT: 'CONTEXT',
  WITHOUT_BODY_CONDITION: 'WITHOUT_BODY_CONDITION',
  WHOLE_REGION: 'WHOLE_REGION',
  REPEAT: 'REPEAT',
})

// 이번 턴에만 보내는 위치 정보. 보낼 것이 없으면 null이다.
export function searchLocation({
  current = null,
  selectedPlaceId = null,
  kakaoPlaceId = null,
  radiusMeters = null,
  previous = null,
}) {
  if (!current && !selectedPlaceId && !kakaoPlaceId && !radiusMeters && !previous) return null
  return { current, selectedPlaceId, kakaoPlaceId, radiusMeters, previous }
}

export function distanceLabel(meters) {
  return meters < 1000 ? `${Math.round(meters)}m` : `${Number((meters / 1000).toFixed(1))}km`
}

// 서버가 실제로 적용한 기준과 범위. 말한 것과 다르게 이해했으면 사용자가 바로 알아챌 수 있다.
export function appliedLabel(location, areas = []) {
  const applied = location?.applied
  if (!applied) return ''
  if (applied.type === LocationType.ADMIN_AREA) return `${areaOf(applied.label, areas)} 안`
  const range = applied.walkMinutes
    ? `걸어서 ${applied.walkMinutes}분`
    : distanceLabel(applied.radiusMeters)
  return `${applied.label}에서 ${range} 안`
}

// 입력창 위에 보이는 "찾는 범위". 말로 정한 위치로 찾았으면 서버가 실제로 적용한 범위를, 아니면 왼쪽에서 고른 지역을 보인다.
export function scopeLabel(filters, location, areas = []) {
  const area = filters.region
    ? filters.city
      ? areaLabel(filters)
      : `${filters.region} 전체`
    : '모든 지역'
  const applied = appliedLabel(location, areas)
  if (!applied)
    return filters.useArea
      ? `${area} · 지도 핀 반경 ${(filters.radius / 1000).toFixed(1)}km 안`
      : area
  // 말한 구는 왼쪽에서 고른 구를 대신한다. 지도 핀 반경은 말한 위치와 함께 쓰지 않는다.
  return filters.region && location.applied.type !== LocationType.ADMIN_AREA
    ? `${area} · ${applied}`
    : applied
}

// 서버의 StraightLineWalkTimeProvider와 같은 추정값: 우회 1.3배, 1분에 67m.
const WALK_DETOUR = 1.3
const WALK_METERS_PER_MINUTE = 67
const EARTH_RADIUS_METERS = 6371008.8

function metersBetween(from, to) {
  const radians = (degrees) => (degrees * Math.PI) / 180
  const latitude = radians(to.latitude - from.latitude)
  const longitude = radians(to.longitude - from.longitude)
  const chord =
    Math.sin(latitude / 2) ** 2 +
    Math.cos(radians(from.latitude)) *
      Math.cos(radians(to.latitude)) *
      Math.sin(longitude / 2) ** 2
  return 2 * EARTH_RADIUS_METERS * Math.asin(Math.sqrt(chord))
}

// 현재 위치에서 잰 거리는 서버가 저장하지 않으려고 보내지 않는다. 그때는 앱이 가진 좌표로 계산한다.
export function placeDistance(place, location, here) {
  let meters = place.distanceMeters
  let minutes = place.walkMinutes
  if (location?.applied?.type === LocationType.CURRENT_LOCATION && here) {
    meters = metersBetween(here, place)
    minutes = Math.ceil((meters * WALK_DETOUR) / WALK_METERS_PER_MINUTE)
  }
  if (!Number.isFinite(meters)) return ''
  return Number.isFinite(minutes)
    ? `${distanceLabel(meters)} · 걸어서 약 ${minutes}분`
    : distanceLabel(meters)
}

// 서버가 이어서 고르라고 준 것. 고르면 같은 질문을 location만 바꿔 다시 보낸다.
export function locationChoices(location, areas = []) {
  const places = (location?.choices || []).map((place) => ({
    // 이름에 이미 구가 들어 있으면(미타사(성동)) 한 번 더 붙이지 않는다.
    label:
      place.city && !place.name.includes(`(${place.city})`)
        ? `${place.name} (${areaOf(place.city, areas)})`
        : place.name,
    // 우리 장소 DB에 없어 카카오에서 찾은 후보에는 카카오 장소 ID만 있다.
    location: place.kakaoPlaceId
      ? { kakaoPlaceId: place.kakaoPlaceId }
      : { selectedPlaceId: place.placeId },
  }))
  const wider = location?.widerRadiusMeters
  return wider
    ? [...places, { label: `${distanceLabel(wider)}로 넓혀서 찾기`, location: { radiusMeters: wider } }]
    : places
}

// 추천할 곳이 없을 때 서버가 쓸 수 있다고 알려 준 다음 검색. 무엇을 어떻게 찾을지는 서버가 앞 결과에 저장해 두었다.
export function nextSearchChoices(reply) {
  return (reply?.nextSearches ?? []).map(({ label, use }) => ({ label, use, location: {} }))
}

// 공식 자료로 확인한 방문 조건.
export const VisitConditionLabels = Object.freeze({
  RESERVATION_REQUIRED: '예약 필요',
  MEMBERS_ONLY: '회원 전용',
})

const SENTENCE_END = /(?<=[.!?])\s+/
// 어미나 문장부호만 다르면("길이다" / "길이에요") 같은 문장으로 본다.
const SAME_SENTENCE_RATIO = 0.8

export function sameSentence(left, right) {
  const [short, long] = [left, right]
    .map((text) => text.replace(/[^\p{L}\p{N}]/gu, ''))
    .sort((a, b) => a.length - b.length)
  if (!short) return false
  if (long.includes(short)) return short.length / long.length >= SAME_SENTENCE_RATIO
  let common = 0
  while (short[common] === long[common]) common++
  return common / long.length >= SAME_SENTENCE_RATIO
}

// 원본 자료의 글에 섞인 HTML 태그를 지운다. 태그로 그리지는 않는다(v-html을 쓰지 않는다).
export function plainText(text) {
  return (text || '')
    .replace(/<(br|\/?p|\/?div|\/?li)\b[^<>]*>/gi, ' ')
    .replace(/<\/?[a-z][^<>]*>/gi, '')
    .replace(/[ \t]{2,}/g, ' ')
    .trim()
}

// 카드에 보일 글. 이유, 소개, 원문 순서로 보고 앞에 이미 나온 문장은 뺀다. 이유는 말한 조건의 근거라서 소개와 겹치면 소개에서 뺀다.
export function placeTexts(description, notes) {
  const lines = notes.map((line) => ({
    ...line,
    text: plainText(line.text),
    citations: line.citations.map((citation) => ({ ...citation, quote: plainText(citation.quote) })),
  }))
  const reasons = lines.flatMap((line) => [
    line.text,
    ...(line.kind === 'REASON' ? line.citations.map((citation) => citation.quote) : []),
  ])
  const introduction = plainText(description)
    .split(SENTENCE_END)
    .filter((sentence) => !reasons.some((reason) => sameSentence(sentence, reason)))
  const shown = [...introduction, ...lines.map((line) => line.text)]
  return {
    introduction: introduction.join(' ').trim(),
    lines: lines.map((line) => ({
      ...line,
      citations: line.citations.filter(
        (citation) =>
          !line.text.includes(citation.quote) &&
          !shown.some((sentence) => sameSentence(sentence, citation.quote)),
      ),
    })),
  }
}
