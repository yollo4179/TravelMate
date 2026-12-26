package com.yollo.TravelMate.domain.place.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.config.observability.SearchTracing;
import com.yollo.TravelMate.domain.place.client.GrpcPlaceSearchTransport;
import com.yollo.TravelMate.domain.place.client.PlaceSearchTransport;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.place.repository.AnchorPlaceRepository;
import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;
import com.yollo.TravelMate.domain.plan.data.request.PlanContext;
import com.yollo.TravelMate.domain.route.client.StraightLineWalkTimeProvider;
import com.yollo.TravelMate.domain.route.client.WalkTimeClient;
import com.yollo.TravelMate.domain.route.client.WalkTimeProvider;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

import io.opentelemetry.api.OpenTelemetry;

/**
 * 설정 파일의 방식마다 질문을 검색해 후보 전체를 순위대로 파일로 남긴다. 검사는 check_*.py가 한다.
 * 유료 호출은 없다. LLM 대신 hand-written-parses.jsonl의 답을 쓰고, 도보 시간은 추정값만 쓴다.
 * Evaluation/tracks/search/review_comparison/README.md 순서로 실행한다.
 */
@EnabledIfEnvironmentVariable(named = "REVIEW_COMPARISON_OUT", matches = ".+")
class ReviewComparisonRunTest {

    private static final Path DATASETS = Path.of("../../Evaluation/datasets");
    /** 말을 나눈 답. 기본은 사람이 쓴 답이고, LLM이 나눈 답을 검사할 때 LocationParseRunTest의 결과를 준다. */
    private static final String PARSES = System.getenv().getOrDefault("REVIEW_COMPARISON_PARSES", "location-v1.0.0/hand-written-parses.jsonl");
    /** 상위 3곳뿐 아니라 후보에 후기 있는 장소가 얼마나 드는지도 보려고 모두 받는다(기본 30곳 + 후기 15곳). */
    private static final int CANDIDATE_COUNT = 45;

    private final ObjectMapper mapper = new ObjectMapper();
    private final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(System.getenv("PLACE_TEST_JDBC_URL")));
    private final LegalDistrictRepository districts = new LegalDistrictRepository(jdbc);

    static Stream<Arguments> configurations() throws IOException {
        JsonNode config = new ObjectMapper().readTree(Path.of(System.getenv("REVIEW_COMPARISON_CONFIG")).toFile());
        return StreamSupport.stream(config.path("configurations").spliterator(), false).map(configuration -> Arguments.of(
                configuration.path("name").asText(),
                configuration.path("port").asInt(),
                QuestionSet.valueOf(config.path("questions").asText().toUpperCase(Locale.ROOT))
        ));
    }

    private enum QuestionSet { DEVELOPMENT, FINAL }

    @ParameterizedTest
    @MethodSource("configurations")
    void run(
            String configuration,
            int port,
            QuestionSet questions
    ) throws IOException {
        var transport = new GrpcPlaceSearchTransport(
                new SearchTracing(OpenTelemetry.noop().getTracer("evaluation")),
                mapper,
                "127.0.0.1:" + port,
                120
        );
        var search = new PlaceSemanticSearchClient(List.of(transport), districts, PlaceSearchTransport.Kind.GRPC);
        ObjectNode output = mapper.createObjectNode().put("configuration", configuration);
        if (questions == QuestionSet.DEVELOPMENT) {
            output.set("development", mapper.valueToTree(questions(search, "search-development-v1.0.0/questions.jsonl")));
        } else {
            output.set("experience", mapper.valueToTree(questions(search, "experience-v1.0.0/questions.jsonl")));
            output.set("location", mapper.valueToTree(location(search)));
            output.set("regression", mapper.valueToTree(regression(search)));
        }
        Path directory = Files.createDirectories(Path.of(System.getenv("REVIEW_COMPARISON_OUT")));
        mapper.writerWithDefaultPrettyPrinter().writeValue(directory.resolve(configuration + ".json").toFile(), output);
        assertThat(output.size()).isGreaterThan(1);
    }

    private List<Map<String, Object>> questions(
            PlaceSemanticSearchClient search,
            String path
    ) throws IOException {
        return lines(path).stream().map(question -> Map.<String, Object>of(
                "id", question.path("id").asText(),
                "results", places(search.search(
                        question.path("query").asText(),
                        question.path("filters").path("region").asText(),
                        question.path("filters").path("city").textValue(),
                        null,
                        CANDIDATE_COUNT,
                        null,
                        RankingMode.RERANKED
                ))
        )).toList();
    }

    private List<Map<String, Object>> location(PlaceSemanticSearchClient search) throws IOException {
        Map<String, JsonNode> parses = lines(PARSES).stream()
                .collect(Collectors.toMap(line -> line.path("id").asText(), Function.identity()));
        var places = new AnchorPlaceRepository(jdbc);
        List<Map<String, Object>> outputs = new ArrayList<>();
        for (JsonNode question : lines("location-v1.0.0/questions.jsonl")) {
            LlmClient llm = mock(LlmClient.class);
            String answer = parses.get(question.path("id").asText()).path("answer").toString();
            when(llm.chat(any(), any(), any())).thenReturn(LlmTurn.builder().content(answer).build());
            var service = new LocationSearchService(
                    new LocationQueryParser(llm, mapper, new DefaultResourceLoader()),
                    List.of(new CurrentLocationResolver(PlaceSearchTransport.Kind.GRPC), new NamedPlaceResolver(places),
                            new SelectedPlaceResolver(places), new AdminAreaResolver(), new NoLocationResolver()),
                    new LocationRangePolicy(500, 1000, 2000, List.of(500, 1000, 2000, 3000)),
                    places,
                    districts,
                    search,
                    new WalkTimeClient(List.of(new StraightLineWalkTimeProvider()), WalkTimeProvider.Kind.STRAIGHT_LINE)
            );
            outputs.add(locationOutput(question.path("id").asText(), service.execute(request(question))));
        }
        return outputs;
    }

    private LocationSearchRequest request(JsonNode question) {
        JsonNode current = question.path("request").path("current_location");
        JsonNode selected = question.path("request").path("selected_place");
        return new LocationSearchRequest(
                question.path("query").asText(),
                question.path("filters").path("region").asText(),
                current.isObject() ? GeoPoint.of(current.path("lat").asDouble(), current.path("lon").asDouble()) : null,
                selected.isObject() ? selected.path("place_id").asLong() : null
        );
    }

    private Map<String, Object> locationOutput(
            String id,
            LocationSearchResponse response
    ) {
        ObjectNode output = mapper.createObjectNode()
                .put("id", id)
                .put("status", response.status().name())
                .put("candidate_count", response.candidateCount());
        output.set("applied_location", mapper.valueToTree(response.appliedLocation()));
        output.set("suggested_expansion", mapper.valueToTree(response.suggestedExpansion()));
        output.set("results", mapper.valueToTree(response.results().stream().map(item -> {
            Map<String, Object> place = place(item.place());
            place.put("distance_meters", item.distanceMeters());
            place.put("estimated_walk_minutes", item.estimatedWalkMinutes());
            return place;
        }).toList()));
        return mapper.convertValue(output, new TypeReference<>() {});
    }

    private List<Map<String, Object>> regression(PlaceSemanticSearchClient search) throws IOException {
        Set<String> excluded = StreamSupport.stream(
                mapper.readTree(DATASETS.resolve("search-regression-v1.0.0/exclusions.json").toFile()).path("excluded").spliterator(), false
        ).map(entry -> entry.path("id").asText()).collect(Collectors.toSet());
        return lines("v1.3.0/golden.jsonl").stream()
                .filter(question -> "answerable".equals(question.path("answerability").asText()))
                .filter(question -> !excluded.contains(question.path("case_id").asText()))
                .map(question -> Map.<String, Object>of(
                        "id", question.path("case_id").asText(),
                        "results", places(regressionSearch(search, question))
                )).toList();
    }

    private static List<PlaceSemanticSearchResult> regressionSearch(
            PlaceSemanticSearchClient search,
            JsonNode question
    ) {
        JsonNode conditions = question.path("conditions");
        JsonNode area = conditions.path("area");
        return search.search(
                question.path("query").asText(),
                conditions.path("region").textValue(),
                conditions.path("city").textValue(),
                conditions.path("category").textValue(),
                CANDIDATE_COUNT,
                area.isObject() ? new PlanContext.Area(
                        PlanContext.AreaType.CIRCLE,
                        new PlanContext.Coordinate(area.path("center").path("latitude").asDouble(), area.path("center").path("longitude").asDouble()),
                        area.path("radius_meters").asInt(),
                        null
                ) : null,
                RankingMode.RERANKED,
                StreamSupport.stream(conditions.path("exclude_place_ids").spliterator(), false).map(JsonNode::asLong).toList()
        );
    }

    private static List<Map<String, Object>> places(List<PlaceSemanticSearchResult> results) {
        return results.stream().map(ReviewComparisonRunTest::place).toList();
    }

    /** 후기 인용은 결과 파일에 남기지 않고 청크 번호만 적는다. */
    private static Map<String, Object> place(PlaceSemanticSearchResult result) {
        Map<String, Object> place = new LinkedHashMap<>();
        place.put("place_id", result.place().id());
        place.put("name", result.place().name());
        place.put("rerank_score", result.rerankScore());
        place.put("evidence", result.evidenceChunks().stream().map(SearchEvidenceChunk::toJson).map(chunk -> Map.of(
                "chunk_id", chunk.path("chunk_id").asText(),
                "similarity", chunk.path("semantic_score").asDouble()
        )).toList());
        return place;
    }

    private List<JsonNode> lines(String path) throws IOException {
        List<JsonNode> rows = new ArrayList<>();
        for (String line : Files.readAllLines(DATASETS.resolve(path))) rows.add(mapper.readTree(line));
        return rows;
    }
}
