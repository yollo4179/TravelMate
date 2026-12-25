// 대화 턴 스트리밍(SSE) 응답을 읽는 모듈. 서버 ConversationStreamEvent와 같은 이벤트 이름을 쓴다.

/** 서버가 보내는 이벤트 종류. 서버 ConversationStreamEvent.Type과 같아야 한다. */
export const ConversationEvent = Object.freeze({
  STATUS: 'STATUS',
  RESULT: 'RESULT',
  ANSWER_DELTA: 'ANSWER_DELTA',
  COMPLETE: 'COMPLETE',
  ERROR: 'ERROR',
})

/**
 * SSE 본문을 끝까지 읽어 이벤트마다 onEvent({ type, payload })를 부른다.
 * 줄이 여러 조각으로 나뉘어 와도(한글 UTF-8, CRLF 포함) 빈 줄 단위로 이벤트 하나를 만든다.
 * COMPLETE를 받으면 끝나고, 받기 전에 끊기면 실패로 본다. 같은 요청을 자동으로 다시 보내지는 않는다.
 */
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
