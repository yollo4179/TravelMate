import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { createHash } from 'node:crypto'
import {
  searchContext,
  planningRequest,
  validateReply,
  displayedResult,
  dialogueCuts,
  cardPreview,
  placeNoteLines,
  partlyConfirmedPlaces,
  areaLabel,
  districtLabel,
  searchLocation,
  appliedLabel,
  scopeLabel,
  placeDistance,
  locationChoices,
  nextSearchChoices,
  placeTexts,
  plainText,
  sameSentence,
  MAX_DISPLAYED_PLACES,
  Intent,
  confirmedAnswer,
} from '../src/conversation/contracts.js'
import { followJob } from '../src/conversation/recommendation.js'
const radiusBounds = { min: 500, max: 10000 }
const filters = {
  latitude: 37.58,
  longitude: 126.99,
  radius: 2000,
  useArea: true,
  region: '서울',
  city: '종로',
  category: '관광지',
  themes: '역사, 조용한 산책',
}
test('explicit radius/location and exact categories survive the API projection', () => {
  const context = searchContext(filters, radiusBounds)
  assert.deepEqual(context.area, {
    type: 'CIRCLE',
    center: { lat: 37.58, lon: 126.99 },
    radiusMeters: 2000,
  })
  assert.equal(context.category, '관광지')
  assert.deepEqual(context.themes, ['역사', '조용한 산책'])
})
test('no selected range means no silent coordinate restriction', () => {
  assert.equal(searchContext({ ...filters, useArea: false }).area, null)
  assert.equal(searchContext({ ...filters, useArea: false }, null).area, null)
})
test('invalid coordinates cannot dispatch a request', () => {
  assert.throws(() => searchContext({ ...filters, latitude: 91 }, radiusBounds))
  assert.throws(() => searchContext({ ...filters, radius: 20 }, radiusBounds))
  assert.throws(() => searchContext({ ...filters, radius: 12000 }, radiusBounds))
})
test('a selected range cannot be sent before the server radius bounds are known', () => {
  assert.throws(() => searchContext(filters, null))
  assert.equal(
    searchContext({ ...filters, radius: 9000 }, { min: 500, max: 9000 }).area.radiusMeters,
    9000,
  )
})
test('incomplete plan conditions are left for clarification, not fabricated', () => {
  assert.equal(
    planningRequest(filters, { startAt: '', endAt: '', transportMode: 'WALK' }, radiusBounds),
    null,
  )
})
test('plan request preserves explicit times, themes and walking preference', () => {
  const request = planningRequest(
    filters,
    {
      startAt: '2027-01-15T10:00:00+09:00',
      endAt: '2027-01-15T12:00:00+09:00',
      transportMode: 'WALK',
    },
    radiusBounds,
  )
  assert.equal(request.context.transportMode, 'WALK')
  assert.deepEqual(request.context.preferences.themes, ['역사', '조용한 산책'])
  assert.equal(request.context.startAt, '2027-01-15T01:00:00.000Z')
  assert.deepEqual(request.requiredStops, [])
})
test('responses require text, known emotion, intent and array candidates/plans', () => {
  const reply = {
    message: '확인한 원문입니다.',
    items: [],
    citations: [],
    emotion: 'GUIDING',
    intent: Intent.RECOMMENDATION,
  }
  assert.equal(validateReply(reply, new Set(['GUIDING'])), reply)
  assert.throws(() => validateReply({ ...reply, items: {} }, new Set(['GUIDING'])))
  assert.throws(() => validateReply({ ...reply, emotion: 'UNKNOWN' }, new Set(['GUIDING'])))
})
test('each character expression has one original image with preserved bytes', async () => {
  const root = new URL('../../../Resouces/Images/LiLi/', import.meta.url)
  const catalog = JSON.parse(await readFile(new URL('catalog.json', root), 'utf8'))
  assert.equal(new Set(catalog.assets.map((item) => item.emotion)).size, 10)
  for (const item of catalog.assets)
    assert.equal(
      createHash('sha256')
        .update(await readFile(new URL(item.file, root)))
        .digest('hex'),
      item.sha256,
    )
})
test('the displayed list keeps screen order so position 1 is the first card the user sees', () => {
  const places = [{ placeId: 173 }, { placeId: 188 }, { placeId: 272 }]
  assert.deepEqual(displayedResult('fc4a7e8f-6fa7-46d6-9254-542ef2d7c342', places), {
    resultId: 'fc4a7e8f-6fa7-46d6-9254-542ef2d7c342',
    placeIds: [173, 188, 272],
  })
})
test('no list is sent rather than a guessed or truncated one', () => {
  assert.equal(displayedResult('result', []), null)
  assert.equal(displayedResult(null, [{ placeId: 1 }]), null)
  const tooMany = Array.from({ length: MAX_DISPLAYED_PLACES + 1 }, (_, index) => ({
    placeId: index + 1,
  }))
  assert.equal(displayedResult('result', tooMany), null)
})
test('each LiLi cut becomes its own bubble, older replies keep their single message', () => {
  const cuts = [
    { text: '찾았어!', emotion: 'HAPPY' },
    { text: '카드에서 봐 줘.', emotion: 'GUIDING' },
  ]
  assert.deepEqual(dialogueCuts({ message: '찾았어!', emotion: 'HAPPY', dialogue: cuts }), cuts)
  assert.deepEqual(dialogueCuts({ message: '안내', emotion: 'NEUTRAL' }), [
    { text: '안내', emotion: 'NEUTRAL' },
  ])
})
test('places with unconfirmed conditions stay apart from the confirmed ones and carry their own notes', () => {
  const lines = [
    { kind: 'CONFIRMED', text: '확인: 공원', citations: [] },
    { kind: 'UNCERTAIN', text: '확실하지 않음: 산책', citations: [] },
    { kind: 'UNVERIFIED', text: '못 찾음: 조용한지', citations: [] },
  ]
  const reply = {
    items: [{ placeId: 1 }],
    placeNotes: [],
    partlyConfirmed: { items: [{ placeId: 2 }], placeNotes: [{ placeId: 2, lines }] },
  }
  assert.deepEqual(partlyConfirmedPlaces(reply), [{ placeId: 2 }])
  assert.deepEqual(placeNoteLines(reply, 2), [])
  assert.deepEqual(placeNoteLines(reply.partlyConfirmed, 2), lines)
  assert.deepEqual(
    placeTexts('나무가 많다.', lines).lines.map((line) => line.text),
    ['확인: 공원', '확실하지 않음: 산책', '못 찾음: 조용한지'],
  )
  assert.deepEqual(partlyConfirmedPlaces({ items: [], partlyConfirmed: null }), [])
  assert.deepEqual(partlyConfirmedPlaces(null), [])
})
test('facts are attached to their own place card', () => {
  const lines = [{ kind: 'REASON', text: '조용해요.', citations: [] }]
  const reply = { placeNotes: [{ placeId: 188, lines }] }
  assert.deepEqual(placeNoteLines(reply, 188), lines)
  assert.deepEqual(placeNoteLines(reply, 189), [])
  assert.deepEqual(placeNoteLines({}, 188), [])
})
test('cards are drawn early only from a running job that has them', () => {
  const preview = { type: 'PLACES', items: [{ placeId: 188 }] }
  assert.equal(cardPreview({ status: 'RUNNING', preview }), preview)
  assert.equal(cardPreview({ status: 'RUNNING', preview: null }), null)
  assert.equal(cardPreview({ status: 'RUNNING', preview: { type: 'PLACES', items: [] } }), null)
  assert.equal(cardPreview({ status: 'SUCCEEDED', preview }), null)
})
const CONFIRMED = { type: 'PLACES', items: [{ placeId: 1 }], placeNotes: [] }
const SECTION = { items: [{ placeId: 2 }], placeNotes: [], line: { text: '딱 맞는지는 확실하지 않지만, 볼 만한 곳은 있어.' } }
async function follow(...jobs) {
  const shown = []
  const answer = await followJob(
    async () => {
      const job = jobs.length > 1 ? jobs.shift() : jobs[0]
      if (job instanceof Error) throw job
      return job
    },
    {
      onCards: (preview) => shown.push(['cards', preview.items.length]),
      onConfirmed: (result) => shown.push(['confirmed', result.items.length]),
      pause: async () => {},
      now: ((time) => () => (time += 1000))(0),
    },
  )
  return { shown, ...answer }
}
const running = (items, answer = null) => ({ status: 'RUNNING', preview: { type: 'PLACES', items, answer } })
test('the confirmed answer is shown once before the section and the finished answer follows', async () => {
  for (const items of [CONFIRMED.items, []]) {
    const answer = { ...CONFIRMED, items }
    const finished = { ...answer, partlyConfirmed: SECTION }
    const { shown, result } = await follow(
      { status: 'QUEUED' },
      running(items),
      running(items, answer),
      running(items, answer),
      { status: 'SUCCEEDED', result: finished },
    )
    assert.deepEqual(shown, [...(items.length ? [['cards', 1]] : []), ['confirmed', items.length]])
    assert.deepEqual(result, finished)
  }
  assert.equal(confirmedAnswer({ status: 'FAILED', preview: { answer: CONFIRMED } }), null)
})
test('the confirmed answer stays when the section is late or the job fails after it', async () => {
  const ready = running(CONFIRMED.items, CONFIRMED)
  for (const after of [ready, { status: 'FAILED' }, new Error('network')])
    assert.deepEqual((await follow(ready, after)).result, CONFIRMED)
  assert.equal((await follow({ status: 'FAILED', errorMessage: '실패' })).error, '실패')
  assert.equal((await follow({ status: 'RUNNING' })).result, null)
  await assert.rejects(follow(running(CONFIRMED.items), new Error('network')))
})
test('a district is shown with its suffix, and a full name is not changed', () => {
  assert.equal(districtLabel('중'), '중구')
  assert.equal(districtLabel('종로'), '종로구')
  assert.equal(districtLabel('종로구'), '종로구')
  assert.equal(areaLabel({ region: '서울', city: '중' }), '서울 중구')
  assert.equal(areaLabel({ region: '서울', city: null }), '서울')
  assert.equal(districtLabel(''), '')
})
test('no location is sent unless the turn needs one', () => {
  assert.equal(searchLocation({}), null)
  assert.equal(searchLocation({ selectedPlaceId: undefined }), null)
  assert.deepEqual(searchLocation({ selectedPlaceId: 7 }), {
    current: null,
    selectedPlaceId: 7,
    kakaoPlaceId: null,
    radiusMeters: null,
    previous: null,
  })
  const previous = { jobId: 'job-1', use: 'CONTEXT' }
  assert.deepEqual(searchLocation({ previous }).previous, previous)
})
test('tags in the original texts are removed, never drawn, and other signs stay', () => {
  const quote = '북촌은 <strong>침묵관광</strong>을 부탁해요.'
  const { introduction, lines } = placeTexts(
    '첫 줄이다.<br />둘째 줄이다. <img src=x onerror="alert(1)">',
    [
      {
        kind: 'REASON',
        text: `장소 설명에 나와 있어요: “${quote}”`,
        citations: [{ quote: '<b>다른</b> 문장이에요.' }],
      },
    ],
  )
  assert.equal(introduction, '첫 줄이다. 둘째 줄이다.')
  assert.equal(lines[0].text, '장소 설명에 나와 있어요: “북촌은 침묵관광을 부탁해요.”')
  assert.equal(lines[0].citations[0].quote, '다른 문장이에요.')
  assert.equal(plainText('3 < 5 이고 7 > 2'), '3 < 5 이고 7 > 2')
})
test('the applied range is shown the way the user would say it', () => {
  const applied = (value) => appliedLabel({ applied: { walkMinutes: null, ...value } })
  assert.equal(
    applied({ type: 'NAMED_PLACE', label: '창경궁', radiusMeters: 1000 }),
    '창경궁에서 1km 안',
  )
  assert.equal(
    applied({ type: 'CURRENT_LOCATION', label: '현재 위치', radiusMeters: 670, walkMinutes: 10 }),
    '현재 위치에서 걸어서 10분 안',
  )
  assert.equal(applied({ type: 'ADMIN_AREA', label: '중', radiusMeters: null }), '중구 안')
  const district = { applied: { type: 'ADMIN_AREA', label: '중', radiusMeters: null } }
  const seoul = { region: '서울', cities: ['종로', '중'] }
  assert.equal(appliedLabel(district, [seoul]), '서울 중구 안')
  assert.equal(appliedLabel(district, [seoul, { region: '부산', cities: ['중'] }]), '중구 안')
  assert.equal(appliedLabel({ status: 'NEED_LOCATION', applied: null }), '')
  assert.equal(appliedLabel(undefined), '')
})
test('the search scope is the range the server applied, or the chosen filters', () => {
  const chosen = { region: '', city: '', useArea: false, radius: 2000 }
  const station = { applied: { type: 'NAMED_PLACE', label: '홍대입구역', radiusMeters: 1000 } }
  assert.equal(scopeLabel(chosen, null), '모든 지역')
  assert.equal(scopeLabel(chosen, station), '홍대입구역에서 1km 안')
  const seoul = { ...chosen, region: '서울', useArea: true }
  assert.equal(scopeLabel({ ...chosen, region: '서울', city: '종로' }, null), '서울 종로구')
  assert.equal(scopeLabel(seoul, null), '서울 전체 · 지도 핀 반경 2.0km 안')
  assert.equal(scopeLabel(seoul, station), '서울 전체 · 홍대입구역에서 1km 안')
  assert.equal(scopeLabel(seoul, { applied: { type: 'ADMIN_AREA', label: '중' } }), '중구 안')
})
test('distance comes from the server, or from the coordinates only the app keeps', () => {
  const named = { applied: { type: 'NAMED_PLACE' } }
  assert.equal(
    placeDistance({ distanceMeters: 320, walkMinutes: 7 }, named, null),
    '320m · 걸어서 약 7분',
  )
  // 도보 시간으로 거른 결과에는 추정 시간이 없다.
  assert.equal(placeDistance({ distanceMeters: 1240 }, named, null), '1.2km')
  const current = { applied: { type: 'CURRENT_LOCATION' } }
  const place = { latitude: 37.57, longitude: 126.98 }
  assert.equal(
    placeDistance(place, current, { latitude: 37.56, longitude: 126.98 }),
    '1.1km · 걸어서 약 22분',
  )
  assert.equal(placeDistance(place, current, null), '')
})
test('a wider range and same-named places are choices, never applied by themselves', () => {
  assert.deepEqual(locationChoices({ choices: [], widerRadiusMeters: 2000 }), [
    { label: '2km로 넓혀서 찾기', location: { radiusMeters: 2000 } },
  ])
  assert.deepEqual(
    locationChoices({
      choices: [{ placeId: 9, name: '미타사', city: '중' }],
      widerRadiusMeters: null,
    }),
    [{ label: '미타사 (중구)', location: { selectedPlaceId: 9 } }],
  )
  assert.equal(
    locationChoices({ choices: [{ placeId: 135, name: '미타사(성동)', city: '성동' }] })[0].label,
    '미타사(성동)',
  )
  assert.deepEqual(
    locationChoices({ choices: [{ kakaoPlaceId: '91', name: '시험카페 가나점', city: '중' }] }),
    [{ label: '시험카페 가나점 (중구)', location: { kakaoPlaceId: '91' } }],
  )
  assert.deepEqual(locationChoices(undefined), [])
})
test('only the searches the server offers become buttons, and pressing one sends back just its use', () => {
  const offered = [{ use: 'SIMILAR_TYPES', label: '비슷한 곳 보기', placeTypes: ['STREET'], seenPlaceIds: [] }]
  assert.deepEqual(nextSearchChoices({ nextSearches: offered }), [
    { label: '비슷한 곳 보기', use: 'SIMILAR_TYPES', location: {} },
  ])
  assert.deepEqual(nextSearchChoices({}), [])
  assert.deepEqual(nextSearchChoices(null), [])
})
test('the same sentence is shown once: reason first, then introduction, then quote', () => {
  const line = (text, ...quotes) => ({
    kind: 'REASON',
    text,
    citations: quotes.map((quote) => ({ evidenceId: 'e', quote })),
  })
  const texts = placeTexts('숲이 우거진 조용한 길이다. 연못이 있다.', [
    line(
      '숲이 우거진 조용한 길이에요.',
      '숲이 우거진 조용한 길이다.',
      '벤치가 많아 쉬기 좋았다.',
    ),
  ])
  assert.equal(texts.introduction, '연못이 있다.')
  // 이유가 인용한 소개 문장은 이유에만 남고, 인용문이 그대로 든 이유에는 원문을 또 붙이지 않는다.
  const quoted = placeTexts('숲길이 조용하다. 연못이 있다.', [
    line('숲이 있어 조용해요.', '숲길이 조용하다.'),
    line('장소 설명에 이렇게 나와 있어요: “연못이 있다.”', '연못이 있다.'),
  ])
  assert.equal(quoted.introduction, '')
  assert.deepEqual(
    quoted.lines.map((shown) => shown.citations.length),
    [1, 0],
  )
  assert.deepEqual(
    texts.lines[0].citations.map((citation) => citation.quote),
    ['벤치가 많아 쉬기 좋았다.'],
  )
  assert.equal(
    placeTexts('연못이 있다. 정자도 있다.', []).introduction,
    '연못이 있다. 정자도 있다.',
  )
  assert.deepEqual(placeTexts(null, []), { introduction: '', lines: [] })
  assert.equal(sameSentence('연못이 있다.', '연못이 있고 숲이 우거진 조용한 길이 이어진다.'), false)
})
