package com.yollo.TravelMate.ai.llm.observation;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

class CoordinateRedactionTest {
    private static final List<String> TRACES = List.of("35.84", "129.21");
    private final ObjectMapper mapper = new ObjectMapper();

    /** 출발지는 요청 본문(문자열), 응답(객체), 일정 프롬프트(문자열 속 문자열)에 모두 들어간다. */
    @Test
    void theOriginIsNotWrittenHoweverOftenItIsWrappedAndPlacesKeepTheirCoordinates(@TempDir Path directory) throws Exception {
        String context = """
                {"origin":{"coordinate":{"lat":35.8401,"lon":129.214},"label":"출발지"},"area":{"center":{"lon":129.214,
                 "lat":35.8401},"radiusMeters":3000}}""";
        var event = mapper.createObjectNode().put("rawBody", context)
                .put("prompt", mapper.writeValueAsString(mapper.writeValueAsString(context)));
        event.set("response", mapper.readTree(context));
        event.putObject("pin").put("latitude", 37.5).put("longitude", 127.0);

        new ExecutionRecorder(directory.toString()).write(event);

        String written = Files.readString(directory.resolve("execution.jsonl"));
        assertThat(TRACES).noneMatch(written::contains);
        var read = mapper.readTree(written);
        assertThat(read.path("response").path("origin").path("coordinate").asText()).isEqualTo("REDACTED");
        assertThat(read.path("response").path("origin").path("label").asText()).isEqualTo("출발지");
        assertThat(mapper.readTree(read.path("rawBody").asText()).path("area").path("radiusMeters").asInt()).isEqualTo(3000);
        assertThat(mapper.readTree(mapper.readTree(mapper.readTree(read.path("prompt").asText()).asText()).asText()).path("area").path("center").asText())
                .isEqualTo("REDACTED");
        assertThat(read.path("pin")).isEqualTo(event.path("pin"));
    }
}
