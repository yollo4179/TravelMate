import axios from 'axios'
import { validateReply } from './contracts'
import { EmotionTags } from './character'
import { API_CONFIG } from '@/utils/Constants'
import { ConversationEvent, readConversationEvents } from './stream'
import { partialAnswerMessage } from './partialAnswer'

// 일반 호출과 스트리밍 호출이 같은 요청 본문을 보내도록 한곳에서 만든다.
function turnBody({ message, history, filters, intentHint, plan, displayed, location }) {
  return {
    message,
    history,
    searchContext: filters,
    intentHint,
    planningRequest: plan,
    displayedResult: displayed,
    // 현재 좌표는 URL이나 헤더가 아니라 이 본문에만 담는다.
    location,
  }
}
export async function conversationTurn({
  message,
  history,
  filters,
  intentHint,
  plan,
  conversationId,
  displayed,
  location,
}) {
  const response = await axios.post(
    '/api/v1/conversation/turns',
    turnBody({ message, history, filters, intentHint, plan, displayed, location }),
    {
      timeout: Number(import.meta.env.VITE_CONVERSATION_TIMEOUT_MS || 120000),
      skipAuthRetry: true,
      headers: { 'Idempotency-Key': crypto.randomUUID(), 'X-Conversation-Id': conversationId },
    },
  )
  return validateReply(response.data, EmotionTags)
}
/**
 * 대화 한 턴을 스트리밍으로 보낸다. LiLi가 쓰는 중인 대사를 onMessage(지금까지의 문장)로,
 * 먼저 확인된 검색 결과를 onResult({ type, data })로 알려 준다.
 * 끝나면 일반 호출(conversationTurn)과 같은 검증을 거친 최종 응답을 돌려준다.
 *
 * @param turn       conversationTurn과 같은 요청 값
 * @param handlers   { accessToken, onMessage, onResult, signal }
 */
export async function conversationTurnStream(turn, { accessToken, onMessage, onResult, signal }) {
  const response = await fetch(`${API_CONFIG.BASE_API_URL}/api/v1/conversation/turns/stream`, {
    method: 'POST',
    credentials: 'include',
    headers: {
      Authorization: `Bearer ${accessToken}`,
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      'Idempotency-Key': crypto.randomUUID(),
      'X-Conversation-Id': turn.conversationId,
      'ngrok-skip-browser-warning': '69420',
    },
    body: JSON.stringify(turnBody(turn)),
    signal,
  })
  if (!response.ok || !response.body) {
    // 서버 오류 응답(ErrorResponse)의 문구를 그대로 보여 준다. 스트림이 시작되기 전이라 처리된 것은 없다.
    const failure = await response.json().catch(() => null)
    throw new Error(failure?.message || `대화 요청을 처리하지 못했습니다. (${response.status})`)
  }
  if (!response.headers.get('content-type')?.includes('text/event-stream')) {
    await response.body.cancel()
    throw new Error('실시간 응답을 받을 수 없습니다.')
  }
  let answerJson = ''
  let completed = null
  await readConversationEvents(response.body, ({ type, payload }) => {
    if (type === ConversationEvent.ANSWER_DELTA) {
      // 조각은 LiLi 응답 JSON의 일부다. 지금까지 모인 JSON에서 message 문장만 꺼내 보여 준다.
      answerJson += payload
      const visible = partialAnswerMessage(answerJson)
      if (visible) onMessage?.(visible)
    }
    if (type === ConversationEvent.RESULT) onResult?.(payload)
    if (type === ConversationEvent.COMPLETE) completed = payload
  })
  return validateReply(completed, EmotionTags)
}

export async function conversationOptions() {
  return (await axios.get('/api/v1/conversation/options')).data
}
export async function recommendationJob(jobId) {
  return (await axios.get(`/api/v1/recommendation-jobs/${encodeURIComponent(jobId)}`)).data
}
