package com.ssafy.travelmate.conversation

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import okio.BufferedSource
import java.io.IOException
import java.io.StringReader

enum class EventType { STATUS, RESULT, ANSWER_DELTA, COMPLETE, ERROR }
enum class Phase { ACCEPTED, SELECTING, SEARCHING, EXPLAINING }
data class StreamEvent(val type: EventType, val payload: JsonElement)

internal const val INTERRUPTED = "응답이 중간에 끊겼습니다. 다시 실행하지 않았습니다."
internal const val STREAM_FAILURE = "응답을 완료하지 못했습니다."

fun readConversationEvents(source: BufferedSource, onEvent: (StreamEvent) -> Unit) {
    var name = ""
    val lines = mutableListOf<String>()
    while (true) {
        // Okio는 줄 끝까지 바이트를 모은 뒤 UTF-8로 변환하므로 한글과 CRLF가 나뉘어 와도 안전하다.
        val line = try {
            source.readUtf8Line()
        } catch (failure: IOException) {
            throw IOException(INTERRUPTED, failure)
        } ?: throw IOException(INTERRUPTED)
        when {
            line.startsWith("event:") -> name = line.substringAfter(':').trim()
            line.startsWith("data:") -> lines.add(line.substringAfter(':').trimStart())
            line.isEmpty() && lines.isNotEmpty() -> {
                val type = EventType.entries.firstOrNull { it.name == name }
                    ?: throw IOException("알 수 없는 응답을 받았습니다.")
                if (type == EventType.ERROR) throw IOException(STREAM_FAILURE)
                val payload = JsonParser.parseString(lines.joinToString("\n"))
                onEvent(StreamEvent(type, payload))
                if (type == EventType.COMPLETE) return
                name = ""
                lines.clear()
            }
        }
    }
}

fun partialAnswerMessage(encoded: String): String {
    val start = encoded.indexOf('{')
    if (start < 0) return ""
    val reader = JsonReader(StringReader(closePartialString(encoded.substring(start))))
    return try {
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == "message") {
                if (reader.peek() != JsonToken.STRING) return ""
                val message = reader.nextString()
                return if (message.lastOrNull()?.isHighSurrogate() == true) message.dropLast(1) else message
            }
            reader.skipValue()
        }
        ""
    } catch (_: IOException) {
        ""
    } catch (_: NumberFormatException) {
        ""
    } catch (_: IllegalStateException) {
        ""
    }
}

// 마지막 문자열에 한해서만 닫는 따옴표를 보충한다. 아직 도착하지 않은 이스케이프는 표시하지 않는다.
private fun closePartialString(encoded: String): String {
    var inside = false
    var cursor = 0
    while (cursor < encoded.length) {
        val character = encoded[cursor]
        if (character == '"') inside = !inside
        if (inside && character == '\\') {
            val size = if (encoded.getOrNull(cursor + 1) == 'u') 6 else 2
            if (cursor + size > encoded.length) break
            cursor += size
        } else cursor++
    }
    return if (inside) encoded.substring(0, cursor) + '"' else encoded
}
