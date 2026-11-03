package com.yollo.TravelMate.ai.llm.derived;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class OpenAiResponseStream {
    private static final ObjectMapper JSON = new ObjectMapper();
    private enum EventType {
        TEXT_DELTA("response.output_text.delta"), COMPLETED("response.completed"),
        FAILED("response.failed"), INCOMPLETE("response.incomplete"), ERROR("error"), OTHER("");

        private final String wireName;
        EventType(String wireName) { this.wireName = wireName; }

        static EventType from(String wireName) {
            return java.util.Arrays.stream(values()).filter(type -> type.wireName.equals(wireName))
                    .findFirst().orElse(OTHER);
        }
    }

    private OpenAiResponseStream() {}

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
                // Usage and tool arguments must still pass the existing guards before executing a tool.
                JsonNode completed = event.get("response");
                if (completed == null || !completed.isObject()) break;
                return completed;
            }
            if (type == EventType.ERROR || type == EventType.FAILED || type == EventType.INCOMPLETE) {
                throw new IOException("OpenAI stream did not complete");
            }
        }
        throw new IOException("OpenAI stream ended without a completed usage receipt");
    }
}
