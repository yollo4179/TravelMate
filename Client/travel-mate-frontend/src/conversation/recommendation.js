import { JobStatus, TerminalJobStatuses, cardPreview, confirmedAnswer } from './contracts.js'

// The job's result is read this often; at 2 s users waited about a second longer on average after it was ready.
const POLL_MS = 500
const WAIT_MS = 180000

/**
 * 추천 작업이 끝날 때까지 읽으면서 준비된 것부터 알린다. 카드 → 이유까지 붙은 확인된 추천 → 끝난 답 순서다.
 * 확인된 추천을 알린 뒤에는 새 구역이 늦거나 실패해도 그 추천이 답이다.
 *
 * @returns {{ result: object|null, error?: string }} result가 null이면 error에 까닭이 있다
 */
export async function followJob(
  readJob,
  {
    onCards,
    onConfirmed,
    pause = () => new Promise((resolve) => setTimeout(resolve, POLL_MS)),
    now = Date.now,
  },
) {
  const deadline = now() + WAIT_MS
  let cardsShown = false
  let confirmed = null
  try {
    while (now() < deadline) {
      const job = await readJob()
      if (job.status === JobStatus.SUCCEEDED && job.result) return { result: job.result }
      if (TerminalJobStatuses.has(job.status))
        return {
          result: confirmed,
          error: job.errorMessage || '추천 결과를 만들지 못했어요. 잠시 후 다시 물어봐 줘.',
        }
      const answer = confirmed ? null : confirmedAnswer(job)
      const preview = cardsShown || confirmed ? null : cardPreview(job)
      if (answer) {
        onConfirmed(answer)
        confirmed = answer
      } else if (preview) {
        onCards(preview)
        cardsShown = true
      }
      await pause()
    }
  } catch (failure) {
    if (!confirmed) throw failure
  }
  return {
    result: confirmed,
    error: '추천 결과가 늦어지고 있어요. 잠시 후 다시 물어봐 줘.',
  }
}
