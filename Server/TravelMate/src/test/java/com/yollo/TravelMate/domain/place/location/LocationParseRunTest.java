package com.yollo.TravelMate.domain.place.location;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.DefaultResourceLoader;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmHttpClients;
import com.yollo.TravelMate.ai.llm.base.LlmProvider;
import com.yollo.TravelMate.ai.llm.budget.InputCountPolicy;
import com.yollo.TravelMate.ai.llm.budget.LlmCallGuard;
import com.yollo.TravelMate.ai.llm.budget.TokenBudget;
import com.yollo.TravelMate.ai.llm.derived.OpenAiLlmClient;
import com.yollo.TravelMate.ai.llm.observation.ExecutionRecorder;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

/** 유료: 위치 질문 12개를 앱과 같은 코드로 OpenAI에 보내 나눈 답을 남긴다. 토큰 수는 같은 폴더의 execution.jsonl에 남는다. */
@EnabledIfEnvironmentVariable(named = "LOCATION_PARSE_OUT", matches = ".+")
class LocationParseRunTest {

    private static final Path QUESTIONS = Path.of("../../Evaluation/datasets/location-v1.0.0/questions.jsonl");
    private static final int MAX_OUTPUT_TOKENS = 1024;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void run() throws IOException {
        Path directory = Files.createDirectories(Path.of(System.getenv("LOCATION_PARSE_OUT")));
        String model = System.getenv("LOCATION_PARSE_MODEL");
        var llm = new OpenAiLlmClient(
                LlmHttpClients.create("https://api.openai.com/v1"),
                System.getenv("OPENAI_API_KEY"),
                TokenBudget.Limits.builder()
                        .provider(LlmProvider.OPENAI)
                        .model(model)
                        .limitsModel(model)
                        .limitsSource("https://developers.openai.com/api/docs/models/gpt-5.4-mini")
                        .contextTokens(400_000)
                        .modelOutputLimit(128_000)
                        .outputReservation(MAX_OUTPUT_TOKENS)
                        .build(),
                new LlmCallGuard(mapper, new ExecutionRecorder(directory.toString()))
        ).inputCountPolicy(InputCountPolicy.LOCAL_BOUND_FIRST);
        var parser = new LocationQueryParser(llm, mapper, new DefaultResourceLoader());
        List<String> answers = new ArrayList<>();
        for (String line : Files.readAllLines(QUESTIONS)) {
            JsonNode question = mapper.readTree(line);
            var answer = mapper.createObjectNode().put("id", question.path("id").asText());
            answer.set("answer", mapper.valueToTree(parser.execute(request(question))));
            answers.add(answer.toString());
        }
        // 이미 있는 답을 덮어쓰지 않아 다시 부른 결과로 바꿔치기할 수 없다.
        Files.write(directory.resolve("llm-parses.jsonl"), answers, java.nio.file.StandardOpenOption.CREATE_NEW);
        assertThat(answers).hasSize(12);
    }

    private static LocationSearchRequest request(JsonNode question) {
        JsonNode current = question.path("request").path("current_location");
        JsonNode selected = question.path("request").path("selected_place");
        return new LocationSearchRequest(
                question.path("query").asText(),
                question.path("filters").path("region").asText(),
                current.isObject() ? GeoPoint.of(current.path("lat").asDouble(), current.path("lon").asDouble()) : null,
                selected.isObject() ? selected.path("place_id").asLong() : null
        );
    }
}
