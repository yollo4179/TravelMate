package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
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
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmHttpClients;
import com.yollo.TravelMate.ai.llm.base.LlmProvider;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.ai.llm.budget.InputCountPolicy;
import com.yollo.TravelMate.ai.llm.budget.LlmCallGuard;
import com.yollo.TravelMate.ai.llm.budget.TokenBudget;
import com.yollo.TravelMate.ai.rerank.derived.BgeRerankerClient;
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
 * 질문마다 검색 상위 10곳을 앱의 RecommendationAnswer에 넣어 추천을 만든다. 유료 호출은 질문마다 최대 두 번이다.
 * OPENAI_API_KEY가 없으면 상위 10곳과 근거만 쓰고 끝난다.
 * 위치 질문의 거리 조건은 검색이 이미 지켰으므로 LLM에 주지 않는다. 현재 좌표도 주지 않는다.
 */
@EnabledIfEnvironmentVariable(named = "REASON_RUN_OUT", matches = ".+")
class RecommendationReasonRunTest {

    private static final Path DATASETS = Path.of("../../Evaluation/datasets");
    private static final int MAX_OUTPUT_TOKENS = 2048;

    private final ObjectMapper mapper = new ObjectMapper();
    private final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(System.getenv("PLACE_TEST_JDBC_URL")));
    private final List<RecommendationJudge.JudgedPlace> judged = new ArrayList<>();
    private String explanationInput;

    private enum QuestionSet {
        DEVELOPMENT("experience-v1.0.0", true),
        EVALUATION("experience-v2.0.0", false);

        private final String dataset;
        private final boolean withLocations;

        QuestionSet(
                String dataset,
                boolean withLocations
        ) {
            this.dataset = dataset;
            this.withLocations = withLocations;
        }
    }

    private record Found(
            String id,
            ConversationRequest request,
            String query,
            ConversationTool.Result result
    ) {}

    @Test
    void run() throws IOException {
        Path directory = Files.createDirectories(Path.of(System.getenv("REASON_RUN_OUT")));
        List<Found> found = search(QuestionSet.valueOf(System.getenv("REASON_RUN_QUESTIONS")));
        Files.write(directory.resolve("candidates.jsonl"), found.stream().map(entry -> candidates(entry).toString()).toList());

        String apiKey = System.getenv("OPENAI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) return;
        var answers = answers(directory, apiKey);
        // 이미 있는 답에 이어 쓰거나 덮어쓰지 않아 다시 부른 결과로 바꿔치기할 수 없다.
        Path output = Files.createFile(directory.resolve("reasons.jsonl"));
        for (Found entry : found) {
            judged.clear();
            explanationInput = null;
            long started = System.nanoTime();
            var response = answers.execute(entry.request(), entry.query(), new RecommendationSearch.Found(new ConversationEvidencePreparation.Prepared(
                    ConversationEvidencePreparation.State.READY, ConversationTool.Name.SEARCH_PLACES, entry.result()), null, false, Map.of()), AppliedConditions.NONE, List.of(), selected -> {}, confirmed -> {});
            ObjectNode row = candidates(entry).put("answerMs", (System.nanoTime() - started) / 1_000_000.0);
            row.set("promptSha256", mapper.valueToTree(Map.of(
                    "judgment", LiliPrompts.sha256(LiliPrompts.Prompt.JUDGMENT),
                    "explanation", LiliPrompts.sha256(LiliPrompts.Prompt.RECOMMENDATION))));
            row.set("judged", mapper.valueToTree(judged));
            row.set("explanationInput", explanationInput == null ? null : mapper.readTree(explanationInput));
            row.put("modelTurns", response.modelTurns()).put("termination", response.termination().name());
            row.set("recommended", mapper.valueToTree(response.items().stream().map(card -> card.path("placeId").asLong()).toList()));
            row.set("placeNotes", mapper.valueToTree(response.placeNotes()));
            row.put("talk", response.message());
            Files.writeString(output, row + "\n", StandardOpenOption.APPEND);
        }
    }

    private List<Found> search(QuestionSet questions) throws IOException {
        var search = new PlaceSemanticSearchClient(List.of(new GrpcPlaceSearchTransport(
                new SearchTracing(OpenTelemetry.noop().getTracer("evaluation")),
                mapper,
                "127.0.0.1:" + System.getenv("REASON_RUN_PORT"),
                120
        )), new LegalDistrictRepository(jdbc), PlaceSearchTransport.Kind.GRPC);
        List<Found> found = new ArrayList<>();
        for (JsonNode question : lines(questions.dataset + "/questions.jsonl")) {
            String query = question.path("query").asText();
            found.add(found(question, query, search.search(query, region(question), null, null,
                    RecommendationEvidence.JUDGED_PLACES, null, RankingMode.RERANKED)));
        }
        if (questions.withLocations) found.addAll(locations(search));
        String only = System.getenv("REASON_RUN_IDS");
        if (only == null || only.isBlank()) return found;
        var ids = Arrays.asList(only.split(","));
        return found.stream().filter(entry -> ids.contains(entry.id())).toList();
    }

    private List<Found> locations(PlaceSemanticSearchClient search) throws IOException {
        Map<String, JsonNode> parses = lines("location-v1.0.0/hand-written-parses.jsonl").stream()
                .collect(Collectors.toMap(line -> line.path("id").asText(), Function.identity()));
        List<Found> found = new ArrayList<>();
        for (JsonNode question : lines("location-v1.0.0/questions.jsonl")) {
            JsonNode answer = parses.get(question.path("id").asText()).path("answer");
            var results = LocationQuestionSearch.execute(question, answer, search, jdbc).results();
            if (!results.isEmpty()) found.add(found(question, answer.path("semantic_query").asText(), results.stream()
                    .map(LocationSearchResponse.Item::place).limit(RecommendationEvidence.JUDGED_PLACES).toList()));
        }
        return found;
    }

    private Found found(
            JsonNode question,
            String query,
            List<PlaceSemanticSearchResult> results
    ) {
        assertThat(results).isNotEmpty();
        var criteria = new PlaceSearchRequest(query, region(question), null, null, List.of(), null,
                RecommendationEvidence.JUDGED_PLACES, RankingMode.RERANKED);
        var evidence = new OriginalEvidenceV1(new ContextPlanPromptFactory(mapper), mapper).execute(
                new SearchModule.Batch(new Resolved(criteria, Map.of()), results),
                ConversationModuleConfig.defaults()
        );
        var context = new PlaceSearchContext(region(question), null, null, List.of(), null, List.of());
        return new Found(
                question.path("id").asText(),
                new ConversationRequest(question.path("query").asText(), null, List.of(), context),
                query,
                evidence
        );
    }

    private RecommendationAnswer answers(
            Path directory,
            String apiKey
    ) {
        String model = System.getenv("REASON_RUN_MODEL");
        var paid = new OpenAiLlmClient(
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
        ).inputCountPolicy(InputCountPolicy.LOCAL_BOUND_FIRST)
                .temperatureByOutput(Map.of(LiliTurnContract.JUDGMENT_NAME, 0.0));
        // 설명 단계에 실제로 넣은 자료만 Faithfulness의 근거로 쓰려고 입력을 남긴다.
        LlmClient recorded = mock(LlmClient.class);
        when(recorded.chat(anyList(), anyList(), any(StructuredOutput.class))).thenAnswer(call -> {
            List<com.yollo.TravelMate.ai.llm.base.LlmMessage> messages = call.getArgument(0);
            StructuredOutput structured = call.getArgument(2);
            if (structured.name().equals(LiliTurnContract.RECOMMENDATION_NAME)) explanationInput = messages.get(messages.size() - 1).content();
            return paid.chat(messages, call.getArgument(1), structured);
        });
        var lili = new LiliTurns(ConversationGenerationPipeline.defaults(recorded), mapper);
        var judge = new RecommendationJudge(lili, mapper) {
            @Override
            public List<JudgedPlace> execute(
                    ConversationRequest request,
                    String query,
                    AppliedConditions applied,
                    RecommendationEvidence evidence,
                    boolean checksSights
            ) {
                judged.addAll(super.execute(request, query, applied, evidence, checksSights));
                return List.copyOf(judged);
            }
        };
        var reranker = new RerankerSupportCheck(new BgeRerankerClient("http://127.0.0.1:8000", new SearchTracing(OpenTelemetry.noop().getTracer("evaluation"))), 0.01);
        return new RecommendationAnswer(new JudgmentReviews(List.of(new NearestReview()), JudgmentReviewScope.NEAREST), judge, new SupportCheck(List.of(reranker), SupportCheckMethod.RERANKER, mapper), new SkippedModifiers(null, null, null, null, mapper, false), new PartlyConfirmedPlaces(null, null, null, null, null, mapper, false, false, java.time.Duration.ZERO), new RecommendationExplainer(lili, reranker, mapper), new ConversationAnswerRenderer(mapper),
                new PlaceCoverageService(new PlaceCoverageRepository(jdbc)), mapper);
    }

    private ObjectNode candidates(Found entry) {
        ObjectNode row = mapper.createObjectNode().put("id", entry.id()).put("message", entry.request().message());
        row.set("evidence", mapper.valueToTree(RecommendationEvidence.of(entry.result(), Map.of()).places()));
        return row;
    }

    private static String region(JsonNode question) {
        return question.path("filters").path("region").asText();
    }

    private List<JsonNode> lines(String path) throws IOException {
        List<JsonNode> rows = new ArrayList<>();
        for (String line : Files.readAllLines(DATASETS.resolve(path))) rows.add(mapper.readTree(line));
        return rows;
    }
}
