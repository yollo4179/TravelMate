package com.yollo.TravelMate.ai.llm.derived;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.budget.ProviderCreditException;

/**
 * OpenAI Responses API의 스트리밍 응답(SSE)을 읽는 유틸리티.
 * 답변 글자 조각은 받는 즉시 넘겨주고, 마지막 response.completed 이벤트의 응답 전체를 돌려준다.
 * 돌려준 응답은 스트리밍이 아닌 호출과 같은 모양이라, 사용량 기록·도구 인자 검증을 그대로 거친다.
 */
public final class OpenAiResponseStream {
    /** 이벤트 한 건(JSON)을 읽는 데 쓴다. 상태가 없어 하나를 공유한다. */
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 이 클래스가 구분하는 OpenAI 스트림 이벤트. wireName은 이벤트의 type 값이고, 그 밖의 이벤트는 OTHER로 무시한다. */
    private enum EventType {
        TEXT_DELTA("response.output_text.delta"), COMPLETED("response.completed"),
        FAILED("response.failed"), INCOMPLETE("response.incomplete"), ERROR("error"), OTHER("");

        private final String wireName;
        EventType(String wireName) { this.wireName = wireName; }

        /** type 값으로 종류를 찾는다. 모르는 값은 OTHER. */
        static EventType from(String wireName) {
            return java.util.Arrays.stream(values()).filter(type -> type.wireName.equals(wireName))
                    .findFirst().orElse(OTHER);
        }
    }

    private OpenAiResponseStream() {}

    /**
     * 스트림을 끝까지 읽는다. "data:" 줄을 모아 빈 줄에서 이벤트 하나로 해석한다.
     *
     * @param body        OpenAI 응답 본문
     * @param onTextDelta 답변 글자 조각을 받을 곳(response.output_text.delta마다 호출)
     * @return response.completed의 응답 전체(사용량과 도구 호출 포함)
     * @throws IOException 실패·중단 이벤트가 오거나, 완료 이벤트 없이 스트림이 끝났을 때.
     *                     사용량 영수증이 없으면 비용을 기록할 수 없으므로 실패로 본다.
     */
    public static JsonNode read(InputStream body, Consumer<String> onTextDelta) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
        var frame = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("data:")) {
                if (!frame.isEmpty()) frame.append('\n');
                frame.append(line.substring(5).stripLeading());
                continue;
            }
            if (!line.isEmpty() || frame.isEmpty()) continue;
            String encoded = frame.toString();
            frame.setLength(0);
            if (encoded.equals("[DONE]")) break;
            JsonNode event = JSON.readTree(encoded);
            EventType type = EventType.from(event.path("type").asText());
            if (type == EventType.TEXT_DELTA) {
                onTextDelta.accept(event.path("delta").asText());
            }
            if (type == EventType.COMPLETED) {
                // 사용량과 도구 인자는 도구를 실행하기 전에 기존 검사를 그대로 거쳐야 하므로, 완료 응답 전체를 돌려준다.
                JsonNode completed = event.get("response");
                if (completed == null || !completed.isObject()) break;
                return completed;
            }
            if (type == EventType.ERROR || type == EventType.FAILED || type == EventType.INCOMPLETE) {
                requireCredit(event);
                throw new IOException("OpenAI stream did not complete");
            }
        }
        throw new IOException("OpenAI stream ended without a completed usage receipt");
    }

    // 스트림은 200으로 열린 뒤에 크레딧 부족을 알릴 수 있다. error는 이벤트에, response.failed는 response.error에 코드를 담는다.
    private static void requireCredit(JsonNode event) {
        JsonNode error = event.path("response").path("error").isObject() ? event.path("response").path("error")
                : event.path("error").isObject() ? event.path("error") : event;
        String type = error.path("type").asText();
        String code = error.path("code").asText();
        if (ProviderCreditException.matches(type, code)) {
            throw new ProviderCreditException("OpenAI 스트림이 중단됐습니다. type=" + type + " code=" + code);
        }
    }
}
