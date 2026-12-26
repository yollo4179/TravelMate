package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.ai.llm.base.LlmHttpClients;
import com.yollo.TravelMate.ai.llm.base.LlmProvider;
import com.yollo.TravelMate.ai.llm.budget.InputCountPolicy;
import com.yollo.TravelMate.ai.llm.budget.LlmCallGuard;
import com.yollo.TravelMate.ai.llm.budget.TokenBudget;
import com.yollo.TravelMate.ai.llm.derived.OpenAiLlmClient;
import com.yollo.TravelMate.ai.llm.observation.ExecutionRecorder;
import com.yollo.TravelMate.config.observability.SearchTracing;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationModuleConfig;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.conversation.pipeline.OriginalEvidenceV1;
import com.yollo.TravelMate.domain.conversation.pipeline.SearchModule;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.conversation.tool.PlaceSearchCriteriaResolver.Resolved;
import com.yollo.TravelMate.domain.place.client.GrpcPlaceSearchTransport;
import com.yollo.TravelMate.domain.place.client.PlaceSearchTransport;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchRequest;
import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;
import com.yollo.TravelMate.domain.place.location.LocationQuestionSearch;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse;
import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;
import com.yollo.TravelMate.domain.place.repository.PlaceCoverageRepository;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;
import com.yollo.TravelMate.domain.plan.prompts.ContextPlanPromptFactory;

import io.opentelemetry.api.OpenTelemetry;

/**
 * 경험 질문 30개와 결과가 있는 위치 질문 10개의 추천 이유를 앱의 추천 프롬프트와 근거 조립 코드로 만든다.
 * OPENAI_API_KEY가 없으면 LLM에 보낼 입력만 쓰고 끝난다. 있으면 유료로 질문마다 한 번 부른다.
 * 위치 검색은 아직 앱 대화에 연결되지 않아, 거리와 도보 시간은 이 실행에서만 후보에 붙인다.
 */
@EnabledIfEnvironmentVariable(named = "REASON_RUN_OUT", matches = ".+")
class RecommendationReasonRunTest {

    private static final Path DATASETS = Path.of("../../Evaluation/datasets");
    private static final int RESULT_COUNT = 3;
    private static final int MAX_OUTPUT_TOKENS = 1024;

    private final ObjectMapper mapper = new ObjectMapper();
    private final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(System.getenv("PLACE_TEST_JDBC_URL")));

    private record Prepared(
            String id,
            ConversationRequest request,
            ConversationTool.Result evidence,
            ObjectNode input
    ) {}

    @Test
    void run() throws IOException {
        Path directory = Files.createDirectories(Path.of(System.getenv("REASON_RUN_OUT")));
        var search = new PlaceSemanticSearchClient(List.of(new GrpcPlaceSearchTransport(
                new SearchTracing(OpenTelemetry.noop().getTracer("evaluation")),
                mapper,
                "127.0.0.1:" + System.getenv("REASON_RUN_PORT"),
                120
        )), new LegalDistrictRepository(jdbc), PlaceSearchTransport.Kind.GRPC);

        List<Prepared> prepared = new ArrayList<>();
        for (JsonNode question : lines("experience-v1.0.0/questions.jsonl")) prepared.add(experience(search, question));
        Map<String, JsonNode> parses = lines("location-v1.0.0/hand-written-parses.jsonl").stream()
                .collect(Collectors.toMap(line -> line.path("id").asText(), Function.identity()));
        for (JsonNode question : lines("location-v1.0.0/questions.jsonl")) {
            JsonNode answer = parses.get(question.path("id").asText()).path("answer");
            var response = LocationQuestionSearch.execute(question, answer, search, jdbc);
            if (!response.results().isEmpty()) prepared.add(location(question, answer, response));
        }
        assertThat(prepared).hasSize(40);
        Files.write(directory.resolve("inputs.jsonl"), prepared.stream().map(entry -> output(entry).toString()).toList());

        String apiKey = System.getenv("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) return;
        LiliTurns lili = lili(directory, apiKey);
        // 이미 있는 답에 이어 쓰거나 덮어쓰지 않아 다시 부른 결과로 바꿔치기할 수 없다.
        Path reasons = Files.createFile(directory.resolve("reasons.jsonl"));
        for (Prepared entry : prepared) {
            String content = lili.call(LiliPrompts.Prompt.RECOMMENDATION, entry.request(), entry.input(),
                    LiliTurnContract.RECOMMENDATION_NAME, LiliTurnContract.recommendationSchema()).content();
            ObjectNode row = output(entry);
            row.set("answer", mapper.readTree(content));
            row.put("rejected_by_app", rejection(lili, content, entry.evidence()));
            Files.writeString(reasons, row + "\n", StandardOpenOption.APPEND);
        }
    }

    private Prepared experience(
            PlaceSemanticSearchClient search,
            JsonNode question
    ) {
        String query = question.path("query").asText();
        String region = question.path("filters").path("region").asText();
        var results = search.search(query, region, null, null, RESULT_COUNT, null, RankingMode.RERANKED);
        return prepare(question, query, evidence(query, region, results));
    }

    private Prepared location(
            JsonNode question,
            JsonNode parsed,
            LocationSearchResponse response
    ) {
        String query = parsed.path("semantic_query").asText();
        var evidence = evidence(query, question.path("filters").path("region").asText(),
                response.results().stream().map(LocationSearchResponse.Item::place).toList());
        ObjectNode data = (ObjectNode) evidence.modelData();
        // 기준 좌표는 사용자의 현재 위치일 수 있어 넣지 않는다. 기준의 종류, 이름, 반경만 넣는다.
        data.set("appliedLocation", mapper.valueToTree(response.appliedLocation()));
        for (int index = 0; index < response.results().size(); index++) {
            var item = response.results().get(index);
            ((ObjectNode) data.path("candidates").get(index))
                    .put("distanceMeters", item.distanceMeters())
                    .put("estimatedWalkMinutes", item.estimatedWalkMinutes());
        }
        return prepare(question, query, evidence);
    }

    private ConversationTool.Result evidence(
            String query,
            String region,
            List<PlaceSemanticSearchResult> results
    ) {
        var criteria = new PlaceSearchRequest(query, region, null, null, List.of(), null, RESULT_COUNT, RankingMode.RERANKED);
        return new OriginalEvidenceV1(new ContextPlanPromptFactory(mapper), mapper).execute(
                new SearchModule.Batch(new Resolved(criteria, Map.of()), results),
                ConversationModuleConfig.defaults()
        );
    }

    /** RecommendationJobService.answer가 LLM에 보내는 것과 같은 입력. */
    private Prepared prepare(
            JsonNode question,
            String query,
            ConversationTool.Result evidence
    ) {
        var context = new PlaceSearchContext(question.path("filters").path("region").asText(), null, null, List.of(), null, List.of());
        var request = new ConversationRequest(question.path("query").asText(), null, List.of(), context);
        var prepared = new ConversationEvidencePreparation.Prepared(
                ConversationEvidencePreparation.State.READY, ConversationTool.Name.SEARCH_PLACES, evidence);
        ObjectNode input = mapper.createObjectNode().put("message", request.message()).put("searchQuery", query);
        input.set("searchContext", mapper.valueToTree(request.searchContext()));
        var serverEvidence = input.putObject("serverEvidence").put("state", prepared.state().name());
        input.set("executionFacts", mapper.valueToTree(RecommendationExecutionFacts.execute(request, prepared)));
        input.set("searchCoverage", mapper.valueToTree(new PlaceCoverageService(new PlaceCoverageRepository(jdbc)).current().facts()));
        serverEvidence.set("data", LiliEvidenceView.of(evidence.modelData()));
        return new Prepared(question.path("id").asText(), request, evidence, input);
    }

    private LiliTurns lili(
            Path directory,
            String apiKey
    ) {
        String model = System.getenv("REASON_RUN_MODEL");
        var llm = new OpenAiLlmClient(
                LlmHttpClients.create("https://api.openai.com/v1"),
                apiKey,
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
        return new LiliTurns(ConversationGenerationPipeline.defaults(llm), mapper);
    }

    /** 앱은 인용이 원문과 다르면 답을 버리고 정해진 문장을 보여준다. 그 경우의 이유를 돌려준다. */
    private static String rejection(
            LiliTurns lili,
            String content,
            ConversationTool.Result evidence
    ) {
        try {
            lili.recommendation(content, evidence.sources());
            return null;
        } catch (Exception exception) {
            return exception.getClass().getSimpleName() + ": " + exception.getMessage();
        }
    }

    private ObjectNode output(Prepared entry) {
        ObjectNode row = mapper.createObjectNode().put("id", entry.id());
        row.put("system_prompt_sha256", LiliPrompts.sha256(LiliPrompts.Prompt.RECOMMENDATION));
        row.set("input", entry.input());
        return row;
    }

    private List<JsonNode> lines(String path) throws IOException {
        List<JsonNode> rows = new ArrayList<>();
        for (String line : Files.readAllLines(DATASETS.resolve(path))) rows.add(mapper.readTree(line));
        return rows;
    }
}
