function stringBoundary(encoded, opening) {
  let cursor = opening + 1
  while (cursor < encoded.length) {
    if (encoded[cursor] === '"') return { end: cursor + 1, closed: true }
    if (encoded[cursor] === '\\') {
      const escapeLength = encoded[cursor + 1] === 'u' ? 6 : 2
      if (cursor + escapeLength > encoded.length) break
      cursor += escapeLength
      continue
    }
    cursor++
  }
  return { end: cursor, closed: false }
}

function skipValue(encoded, start) {
  let depth = 0
  let cursor = start
  while (cursor < encoded.length) {
    const character = encoded[cursor]
    if (character === '"') {
      const boundary = stringBoundary(encoded, cursor)
      if (!boundary.closed) return encoded.length
      cursor = boundary.end
      continue
    }
    if (character === '[' || character === '{') depth++
    if (character === ']' || character === '}') depth--
    if (depth < 0 || (depth === 0 && character === ',')) return cursor
    cursor++
  }
  return cursor
}

export function partialAnswerMessage(encoded) {
  let cursor = encoded.indexOf('{') + 1
  if (cursor === 0) return ''
  try {
    while (cursor < encoded.length) {
      while (/\s/.test(encoded[cursor] ?? '') && cursor < encoded.length) cursor++
      if (encoded[cursor] !== '"') return ''
      const keyEnd = stringBoundary(encoded, cursor)
      if (!keyEnd.closed) return ''
      const key = JSON.parse(encoded.slice(cursor, keyEnd.end))
      cursor = keyEnd.end
      while (/\s/.test(encoded[cursor] ?? '') && cursor < encoded.length) cursor++
      if (encoded[cursor++] !== ':') return ''
      while (/\s/.test(encoded[cursor] ?? '') && cursor < encoded.length) cursor++
      if (key === 'message') {
        if (encoded[cursor] !== '"') return ''
        const boundary = stringBoundary(encoded, cursor)
        const literal = encoded.slice(cursor, boundary.end) + (boundary.closed ? '' : '"')
        const message = JSON.parse(literal)
        // Do not paint half a surrogate pair when a Unicode escape crosses events.
        return message.replace(/[\uD800-\uDBFF]$/, '')
      }
      cursor = skipValue(encoded, cursor)
      if (encoded[cursor++] !== ',') return ''
    }
  } catch {
    return ''
  }
  return ''
}
