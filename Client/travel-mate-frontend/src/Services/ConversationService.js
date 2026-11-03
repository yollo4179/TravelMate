export const ConversationEvent = Object.freeze({
  STATUS: 'STATUS',
  RESULT: 'RESULT',
  ANSWER_DELTA: 'ANSWER_DELTA',
  COMPLETE: 'COMPLETE',
  ERROR: 'ERROR',
})

export async function readConversationEvents(body, onEvent) {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  let pending = ''
  let eventName = ''
  let payloadLines = []
  let completed = false

  const consumeLine = (line) => {
    if (line.startsWith('event:')) eventName = line.slice(6).trim()
    if (line.startsWith('data:')) payloadLines.push(line.slice(5).trimStart())
    if (line !== '' || payloadLines.length === 0) return
    const payload = JSON.parse(payloadLines.join('\n'))
    if (!Object.values(ConversationEvent).includes(eventName)) {
      throw new Error('알 수 없는 응답을 받았습니다.')
    }
    if (eventName === ConversationEvent.ERROR) throw new Error('응답을 완료하지 못했습니다.')
    onEvent({ type: eventName, payload })
    completed ||= eventName === ConversationEvent.COMPLETE
    eventName = ''
    payloadLines = []
  }

  try {
    while (!completed) {
      const { value, done } = await reader.read()
      pending += decoder.decode(value, { stream: !done })
      let newline
      while ((newline = pending.indexOf('\n')) >= 0) {
        consumeLine(pending.slice(0, newline).replace(/\r$/, ''))
        pending = pending.slice(newline + 1)
      }
      if (done) break
    }
    if (!completed) throw new Error('응답이 중간에 끊겼습니다. 다시 실행하지 않았습니다.')
  } finally {
    await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
}

export async function streamConversation(request, { accessToken, signal, onEvent }) {
  const response = await fetch('/api/v1/conversation/turns/stream', {
    method: 'POST',
    credentials: 'include',
    headers: {
      Authorization: `Bearer ${accessToken}`,
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      'Idempotency-Key': crypto.randomUUID(),
    },
    body: JSON.stringify(request),
    signal,
  })
  if (!response.ok || !response.body) throw new Error('검색 요청을 처리하지 못했습니다.')
  if (!response.headers.get('content-type')?.includes('text/event-stream')) {
    await response.body.cancel()
    throw new Error('실시간 응답을 받을 수 없습니다.')
  }
  await readConversationEvents(response.body, onEvent)
}
