package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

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
import com.yollo.TravelMate.ai.rerank.derived.BgeRerankerClient;
import com.yollo.TravelMate.config.observability.SearchTracing;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationModuleConfig;
import com.yollo.TravelMate.domain.conversation.pipeline.OriginalEvidenceV1;
import com.yollo.TravelMate.domain.conversation.pipeline.SearchModule;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.conversation.tool.ConversationToolRegistry;
import com.yollo.TravelMate.domain.conversation.tool.PlaceSearchCriteriaResolver.Resolved;
import com.yollo.TravelMate.domain.place.client.GrpcPlaceSearchTransport;
import com.yollo.TravelMate.domain.place.client.PlaceSearchTransport;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchRequest;
import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;
import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.repository.PlaceClosureRepository;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;
import com.yollo.TravelMate.domain.plan.prompts.ContextPlanPromptFactory;

import io.opentelemetry.api.OpenTelemetry;

/**
 * 앱이 판정하는 상위 10곳 다음의 11~30위도 앱의 판정과 근거 확인에 넣어, 후보 단계에서 놓친 곳이 있는지 잰다.
 * LLM은 fixed_search/replay_proxy.py를 거쳐 부른다. 1~10위는 앱과 입력이 같은지 확인하는 데 쓴다.
 * 실행 방법은 Evaluation/tracks/search/fixed_search/README.md에 있다.
 */
@EnabledIfEnvironmentVariable(named = "DEEPER_RUN_OUT", matches = ".+")
class DeeperCandidatesRunTest {

    private static final Path QUESTIONS = Path.of("../../Evaluation/datasets/experience-fixed-search-v1.0.0/queries.jsonl");
    private static final int CANDIDATES = 30;
    private static final double APP_MIN_SUPPORT_SCORE = 0.01;
    private static final int MAX_OUTPUT_TOKENS = 2048;
    private static final int PARALLEL_CALLS = 4;

    private final ObjectMapper mapper = new ObjectMapper();
    private final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(System.getenv("PLACE_TEST_JDBC_URL")));
    private final SearchTracing tracing = new SearchTracing(OpenTelemetry.noop().getTracer("evaluation"));
    private final VisitClosures closures = new VisitClosures(new PlaceClosureRepository(jdbc));
    private final PlaceSemanticSearchClient search = new PlaceSemanticSearchClient(
            List.of(new GrpcPlaceSearchTransport(tracing, mapper, "127.0.0.1:50061", 60)),
            new LegalDistrictRepository(jdbc),
            PlaceSearchTransport.Kind.GRPC
    );
    private final RerankerSupportCheck check = new RerankerSupportCheck(new BgeRerankerClient("http://127.0.0.1:8000", tracing), APP_MIN_SUPPORT_SCORE);

    /** @param firstRank 이 묶음의 첫 장소 순위 */
    private record Window(
            String id,
            int firstRank,
            ConversationRequest request,
            String query,
            RecommendationEvidence evidence
    ) {}

    @Test
    void run() throws IOException {
        Path directory = Path.of(System.getenv("DEEPER_RUN_OUT"));
        Set<String> ids = Set.of(System.getenv("DEEPER_RUN_IDS").split(","));
        List<Window> windows = Files.readAllLines(QUESTIONS).stream().map(this::json)
                .filter(question -> ids.contains(question.path("id").asText())).flatMap(this::windows).toList();
        var judge = new RecommendationJudge(lili(directory), mapper);
        // 프록시가 한꺼번에 받는 연결이 적어 몇 개씩만 나란히 묻는다. 답은 입력마다 따로라 순서에 영향을 받지 않는다.
        Files.write(directory.resolve("judged.jsonl"), new ForkJoinPool(PARALLEL_CALLS).submit(
                () -> windows.parallelStream().map(window -> row(window, judge).toString()).toList()).join());
    }

    private Stream<Window> windows(JsonNode question) {
        String query = question.path("router").path("search_query").asText();
        String region = question.path("router").path("requested_region").asText();
        var request = new ConversationRequest(question.path("query").asText(), null, List.of(), new PlaceSearchContext(region, null, null, List.of(), null, List.of()));
        List<PlaceSemanticSearchResult> results = search.search(query, region, null, null, CANDIDATES, null, RankingMode.RERANKED,
                closures.execute(request).placeIds());
        assertThat(results).hasSizeGreaterThan(RecommendationEvidence.JUDGED_PLACES);
        return IntStream.iterate(0, first -> first < results.size(), first -> first + RecommendationEvidence.JUDGED_PLACES).mapToObj(first -> new Window(
                question.path("id").asText(),
                first + 1,
                request,
                query,
                evidence(request, query, results.subList(first, Math.min(first + RecommendationEvidence.JUDGED_PLACES, results.size())))
        ));
    }

    /** 닫은 시설과 오래된 소개를 빼는 규칙까지 앱과 같도록 앱의 검색 단계를 그대로 지난다. */
    private RecommendationEvidence evidence(
            ConversationRequest request,
            String query,
            List<PlaceSemanticSearchResult> places
    ) {
        var criteria = new PlaceSearchRequest(query, null, null, null, List.of(), null, RecommendationEvidence.JUDGED_PLACES, RankingMode.RERANKED);
        ConversationTool.Result result = new OriginalEvidenceV1(new ContextPlanPromptFactory(mapper), mapper).execute(
                new SearchModule.Batch(new Resolved(criteria, Map.of()), places), ConversationModuleConfig.defaults());
        var preparation = mock(ConversationEvidencePreparation.class);
        when(preparation.prepare(any(), any(), any(), any())).thenReturn(new ConversationEvidencePreparation.Prepared(
                ConversationEvidencePreparation.State.READY, ConversationTool.Name.SEARCH_PLACES, result));
        var found = new RecommendationSearch(null, null, preparation, null, null, new ConversationToolRegistry(List.of()),
                new PlaceCardRepository(jdbc), closures, null, null, mapper, RecommendationSearch.QueryMode.ROUTED)
                .execute("", UUID.randomUUID(), request, query, new LocationQuery(
                        query, new LocationQuery.Location(LocationType.NONE, null, null), new LocationQuery.Range(null, null, null, null), List.of()), false);
        return RecommendationEvidence.of(found.prepared().result(), found.unusableSentences());
    }

    private ObjectNode row(
            Window window,
            RecommendationJudge judge
    ) {
        List<JudgedPlace> judged = judge.execute(window.request(), window.query(), AppliedConditions.of(window.request().searchContext(), null), window.evidence(), false);
        ObjectNode row = mapper.createObjectNode().put("id", window.id()).put("firstRank", window.firstRank());
        row.set("judged", mapper.valueToTree(judged));
        row.set("checked", mapper.valueToTree(check.execute(judged)));
        return row;
    }

    private LiliTurns lili(Path directory) {
        String model = System.getenv("DEEPER_RUN_MODEL");
        var client = new OpenAiLlmClient(
                LlmHttpClients.create("http://127.0.0.1:18080/v1"),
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
        ).inputCountPolicy(InputCountPolicy.LOCAL_BOUND_FIRST)
                .streaming(true)
                .temperatureByOutput(Map.of(LiliTurnContract.JUDGMENT_NAME, 0.0));
        return new LiliTurns(ConversationGenerationPipeline.defaults(client), mapper);
    }

    private JsonNode json(String line) {
        try {
            return mapper.readTree(line);
        } catch (IOException exception) {
            throw new IllegalArgumentException(exception);
        }
    }
}
