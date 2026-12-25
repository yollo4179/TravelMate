// What the user waits for in one turn, marked with the browser's User Timing API so the waits show up in
// DevTools (Performance panel "Timings" track, or performance.getEntriesByType('measure') in the console).
export const TurnMilestone = Object.freeze({
  FIRST_LINE: 'first-line',
  CARDS: 'cards',
  DONE: 'done',
})

const PREFIX = 'lili-turn'
const START = `${PREFIX}:start`

export function startTurn() {
  performance.mark(START)
}

// measure() starts from the latest start mark, so earlier turns' measures stay for comparison.
export function reached(milestone) {
  if (!performance.getEntriesByName(START, 'mark').length) return null
  return performance.measure(`${PREFIX}:${milestone}`, START).duration
}
