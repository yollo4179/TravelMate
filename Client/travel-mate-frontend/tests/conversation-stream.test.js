import test from 'node:test'
import assert from 'node:assert/strict'
import { readConversationEvents } from '../src/Services/ConversationService.js'
import { partialAnswerMessage } from '../src/utils/PartialAnswer.js'

test('delivers an event before the stream is finished and handles split UTF-8 and CRLF', async () => {
  let output
  const body = new ReadableStream({ start(controller) { output = controller } })
  const observed = []
  const reading = readConversationEvents(body, (event) => observed.push(event))
  const encoded = new TextEncoder().encode('event: ANSWER_DELTA\r\ndata: "안녕"\r\n\r\n')
  for (const byte of encoded) output.enqueue(Uint8Array.of(byte))
  await new Promise((resolve) => setImmediate(resolve))
  assert.equal(observed.length, 1)
  assert.equal(observed[0].payload, '안녕')
  output.enqueue(new TextEncoder().encode('event: COMPLETE\ndata: {"termination":"COMPLETED"}\n\n'))
  await reading
  assert.equal(observed[1].type, 'COMPLETE')
})

test('a dropped stream is an error and never silently retries', async () => {
  const body = new ReadableStream({ start(controller) { controller.close() } })
  await assert.rejects(readConversationEvents(body, () => {}), /중간에 끊겼습니다/)
})

test('provider error is not accepted as completion', async () => {
  const body = new ReadableStream({ start(controller) {
    controller.enqueue(new TextEncoder().encode('event: ERROR\ndata: {"message":"failed"}\n\n'))
    controller.close()
  } })
  await assert.rejects(readConversationEvents(body, () => {}), /완료하지 못했습니다/)
})

test('message displays incrementally without exposing keys or incomplete JSON escapes', () => {
  const response = JSON.stringify({ message: '궁궐 "안내"\n안녕 👋', citations: [] })
  for (let length = 0; length < response.length; length++) {
    const message = partialAnswerMessage(response.slice(0, length))
    assert.ok('궁궐 "안내"\n안녕 👋'.startsWith(message))
  }
  assert.equal(partialAnswerMessage(response), '궁궐 "안내"\n안녕 👋')
})

test('escaped Unicode and reordered fields do not confuse message extraction', () => {
  const response = '{"citations":[{"quote":"message: }"}],"message":"\\uAD81\\uD83D\\uDC4B"}'
  assert.equal(partialAnswerMessage(response), '궁👋')
  assert.equal(partialAnswerMessage('{"message":"\\uAD'), '')
  assert.equal(partialAnswerMessage('{"message":"\\uD83D'), '')
})
