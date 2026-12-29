package com.yollo.TravelMate;

import static com.yollo.TravelMate.SearchEvidenceFixtures.ORIGINAL;
import static com.yollo.TravelMate.SearchEvidenceFixtures.WALK;
import static com.yollo.TravelMate.SearchEvidenceFixtures.chunk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.FileSystemUtils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yollo.TravelMate.domain.conversation.service.LiliTurnContract;
import com.yollo.TravelMate.grpc.search.v1.Coordinate;
import com.yollo.TravelMate.grpc.search.v1.PlaceItem;
import com.yollo.TravelMate.grpc.search.v1.RecommendRequest;
import com.yollo.TravelMate.grpc.search.v1.RecommendResponse;
import com.yollo.TravelMate.grpc.search.v1.RecommendationSearchGrpc;
import com.yollo.TravelMate.jwt.JwtTokenProvider;
import com.yollo.TravelMate.redis.RedisKeyType;

import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.stub.StreamObserver;

/**
 * 서버를 실제로 띄워 현재 좌표가 든 요청을 HTTP로 보낸 뒤, 로그·DB·LLM 입력을 모두 검색해 그 좌표가 없는지 확인한다.
 * 카카오가 준 좌표·주소·지점 이름도 같은 방법으로 찾는다. LLM, 카카오와 검색 서버는 이 테스트가 연 로컬 서버라 유료 호출이 없다. PLACE_TEST_JDBC_URL(사용자·비밀번호 포함)이 있을 때만 돈다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
@EnabledIfEnvironmentVariable(named = "PLACE_TEST_JDBC_URL", matches = "jdbc:postgresql:.+")
@ContextConfiguration(initializers = CurrentLocationPrivacyTest.DevtoolsDefaults.class)
@DirtiesContext
class CurrentLocationPrivacyTest {

    private static final double LATITUDE = 37.4711987;
    private static final double LONGITUDE = 127.1893123;
    // 반올림하거나 잘라서 남긴 좌표도 찾도록 소수점 넷째 자리까지만 찾는다.
    private static final List<String> TRACES = List.of("37.4711", "37.4712", "127.1893");
    private static final double KAKAO_LATITUDE = 37.4733987;
    private static final double KAKAO_LONGITUDE = 127.1993123;
    private static final List<String> KAKAO_TRACES = List.of("37.4733", "37.4734", "127.1993", "시험비밀로", "비밀지점", "교통비밀분류");
    private static final Map<String, String> KAKAO_ANSWERS = Map.of(
            "시험역", kakaoPlaces(kakaoPlace("9001", "시험역", KAKAO_LATITUDE)),
            "시험카페", kakaoPlaces(kakaoPlace("9002", "시험카페 비밀지점A", KAKAO_LATITUDE), kakaoPlace("9003", "시험카페 비밀지점B", KAKAO_LATITUDE + 0.01))
    );
    private static final List<String> TURN_PATHS = List.of("/api/v1/conversation/turns", "/api/v1/conversation/turns/stream");
    private static final Pattern CREDENTIALS = Pattern.compile("[?&]user=([^&]+)&password=([^&]+)");
    private static final Duration JOB_TIMEOUT = Duration.ofSeconds(30);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Map<String, String> ANSWERS = Map.of(
            "lili_router_v1", """
                    {"branch":"SEARCH_PLACES","intent":"RECOMMENDATION","search_query":"조용히 쉴 곳","requested_region":null,
                     "requested_city":null,"exclude_positions":[],"emotion":"HAPPY","message":"찾아볼게!","choices":[]}""",
            "location_query_v1", """
                    {"semantic_query":"조용히 쉴 곳","location":{"type":"CURRENT_LOCATION","name":null,"city":null},
                     "range":{"distance_meters":null,"walk_minutes":10,"travel_mode":"WALK","phrase":null},"exclude_place_names":[]}""",
            LiliTurnContract.BODY_CONDITION_NAME, """
                    {"company":"SAME_OR_UNSAID","body_condition":null,"hard_to_move":"NO","rest_message":null,"rest_query":null}""",
            "second_judgment", "{\"items\":[{\"number\":1,\"missing\":\"\",\"rating\":\"맞음\"}]}",
            "recommendation_judgment_v1", """
                    {"conditions":["조용함"],"places":[{"placeId":101,"judgments":[
                     {"condition":1,"supports":[1],"opposes":[],"verdict":"MET"}],"inconvenience":[]}]}""",
            "condition_levels_v2", """
                    {"conditions":[{"id":1,"role":"WANTED","parts":[{"said":"조용히","basis":"WISH","text":"조용함","label":"조용함","ifNotMet":"아쉽다","level":"PREFER"}]}],
                     "missedMusts":[],"placeTypes":[],"excludedPlaceTypes":[]}""",
            "recommendation_explanation_v2", """
                    {"facts":[],"talk":{"text":"골라 봤어!","emotion":"HAPPY"}}"""
    );

    private static final List<String> llmInputs = new CopyOnWriteArrayList<>();
    private static final List<String> kakaoRequests = new CopyOnWriteArrayList<>();
    private static final List<Coordinate> searchedCenters = new CopyOnWriteArrayList<>();
    private static HttpServer llmServer;
    private static Server searchServer;
    private static Path observations;

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired JwtTokenProvider tokens;
    private final String userUid = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void useLocalServers(DynamicPropertyRegistry properties) throws IOException {
        observations = Files.createTempDirectory("location-privacy");
        llmServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        llmServer.createContext("/", CurrentLocationPrivacyTest::answer);
        llmServer.createContext("/v2/local/search/keyword.json", CurrentLocationPrivacyTest::answerKakao);
        llmServer.createContext("/rerank", CurrentLocationPrivacyTest::answerRerank);
        llmServer.start();
        searchServer = ServerBuilder.forPort(0).addService(new NearbySearch()).build().start();
        String jdbcUrl = System.getenv("PLACE_TEST_JDBC_URL");
        Matcher credentials = CREDENTIALS.matcher(jdbcUrl);
        assertThat(credentials.find()).isTrue();
        Map.ofEntries(
                Map.entry("spring.datasource.url", jdbcUrl),
                Map.entry("spring.datasource.username", credentials.group(1)),
                Map.entry("spring.datasource.password", credentials.group(2)),
                // 시험 DB에 쌓인 변경 기록이 실제 Kafka로 나가지 않게 막는다.
                Map.entry("spring.kafka.bootstrap-servers", "127.0.0.1:1"),
                Map.entry("travelmate.search.transport", "GRPC"),
                Map.entry("travelmate.search.grpc-target", "127.0.0.1:" + searchServer.getPort()),
                Map.entry("travelmate.observation.directory", observations.toString()),
                Map.entry("llm.provider", "OPENAI"),
                Map.entry("openai.base-url", "http://127.0.0.1:" + llmServer.getAddress().getPort()),
                Map.entry("openai.api-key", "test-key"),
                Map.entry("embedding.server.url", "http://127.0.0.1:" + llmServer.getAddress().getPort()),
                Map.entry("kakao.local.base-url", "http://127.0.0.1:" + llmServer.getAddress().getPort()),
                Map.entry("kakao.rest-api-key", "test-kakao-key"),
                Map.entry("openai.model", "gpt-mock"),
                Map.entry("travelmate.llm.daily-cost.prices", "gpt-mock=0.01/0.01"),
                Map.entry("openai.limits-model", "gpt-mock"),
                Map.entry("openai.limits-source", "MOCK limits"),
                Map.entry("openai.context-tokens", "400000"),
                Map.entry("openai.model-output-limit", "128000")
        ).forEach((name, value) -> properties.add(name, () -> value));
    }

    @AfterAll
    static void stopServers() throws IOException {
        llmServer.stop(0);
        searchServer.shutdownNow();
        FileSystemUtils.deleteRecursively(observations);
    }

    @BeforeEach
    void addUser() {
        llmInputs.clear();
        kakaoRequests.clear();
        searchedCenters.clear();
        assertThat(rowsWithCoordinates()).as("시험 좌표가 처음부터 DB에 없어야 검색 결과를 믿을 수 있다").isEmpty();
        jdbc.update("INSERT INTO users (uid, user_id, email, nickname, role, status, provider) VALUES (?, ?, ?, ?, 'USER', 'ACTIVE', 'LOCAL')",
                userUid, userUid, userUid + "@example.test", userUid);
    }

    @AfterEach
    void removeUser() {
        jdbc.update("DELETE FROM users WHERE uid = ?", userUid);
    }

    @ParameterizedTest
    @FieldSource("TURN_PATHS")
    void theCurrentCoordinatesReachOnlyTheSearchServer(
            String path,
            CapturedOutput output
    ) throws Exception {
        ResponseEntity<String> accepted = send(path, "{\"latitude\": %s, \"longitude\": %s}".formatted(LATITUDE, LONGITUDE));
        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode job = finishedJob();

        // 좌표가 실제로 검색에 쓰였고, 검색할 기록이 비어 있지 않은지 먼저 확인한다.
        assertThat(searchedCenters).containsExactly(Coordinate.newBuilder().setLat(LATITUDE).setLon(LONGITUDE).build());
        assertThat(job.path("location").path("applied").path("type").asText()).isEqualTo("CURRENT_LOCATION");
        assertThat(job.path("items")).hasSize(1);
        assertThat(llmInputs).as("라우터, 위치 분석, 몸 상태 확인, 판정, 근거 확인, 조건 나누기, 설명").hasSize(7);
        String observed = Files.readString(observations.resolve("execution.jsonl"));
        assertThat(observed).contains("REDACTED", "EVIDENCE_PREPARATION", "\"locationType\":\"CURRENT_LOCATION\"");
        assertThat(output.getAll()).contains("위치 검색: type=CURRENT_LOCATION");

        assertThat(repeatedQuestions()).as("라우터와 위치 분석이 받아 둔 답").hasSizeGreaterThanOrEqualTo(2);
        assertNowhere(output, accepted.getBody() + job);
        // 거리를 여러 개 저장하면 좌표를 되짚을 수 있다.
        assertThat(job.path("items").get(0).has("distanceMeters")).isFalse();
    }

    /** 현재 좌표를 함께 보내도 카카오에는 말한 이름만 가고, 카카오가 준 값은 앱에 돌려줄 때만 쓴다. */
    @ParameterizedTest
    @FieldSource("TURN_PATHS")
    void whatKakaoReturnsIsUsedOnlyWithinTheRequest(
            String path,
            CapturedOutput output
    ) throws Exception {
        send(path, "시험역 근처 조용한 곳", "{\"current\": {\"latitude\": %s, \"longitude\": %s}}".formatted(LATITUDE, LONGITUDE));
        JsonNode job = finishedJob();

        assertThat(searchedCenters).containsExactly(Coordinate.newBuilder().setLat(KAKAO_LATITUDE).setLon(KAKAO_LONGITUDE).build());
        assertThat(job.path("location").path("kakaoAnchor").path("placeId").asText()).isEqualTo("9001");
        // 약 0.7km 떨어진 시험 장소. 거리는 응답에만 있고 저장된 결과에는 없다.
        assertThat(job.path("items").get(0).path("distanceMeters").asInt()).isBetween(500, 1000);
        assertThat(storedResult()).contains("kakaoAnchor").doesNotContain("distanceMeters");
        assertThat(kakaoRequests).isNotEmpty().allSatisfy(request -> assertThat(request).isEqualTo("query=시험역&size=15"));
        assertNowhere(output, job.toString());
        assertKakaoNowhere(output);
        assertThat(job.toString()).doesNotContain("37.4733", "127.1993", "시험비밀로");
    }

    @Test
    void kakaoChoicesAreShownButNotStoredAndTheChosenIdIsEnoughToContinue(CapturedOutput output) throws Exception {
        send(TURN_PATHS.get(0), "시험카페 근처 조용한 곳", "{}");
        JsonNode location = finishedJob().path("location");

        assertThat(location.path("status").asText()).isEqualTo("AMBIGUOUS_PLACE");
        assertThat(location.path("choices").findValuesAsText("name")).containsExactly("시험카페 비밀지점A", "시험카페 비밀지점B");
        assertThat(searchedCenters).isEmpty();
        assertKakaoNowhere(output);

        jdbc.update("DELETE FROM recommendation_jobs WHERE user_uid = ?", userUid);
        send(TURN_PATHS.get(0), "시험카페 근처 조용한 곳", "{\"kakaoPlaceId\": \"9002\"}");
        assertThat(finishedJob().path("location").path("applied").path("label").asText()).isEqualTo("시험카페");
        assertThat(searchedCenters).hasSize(1);
        assertKakaoNowhere(output);
    }

    /** 위치를 허락한 뒤에는 라우터와 위치 분석을 다시 부르지 않고, 이어지는 말도 저장한 조건으로 찾는다. 저장한 조건에도 좌표는 없다. */
    @Test
    void theSearchGoesOnFromTheStoredConditionsWithoutStoringCoordinates(CapturedOutput output) throws Exception {
        send(TURN_PATHS.get(0), "null");
        assertThat(finishedJob().path("location").path("status").asText()).isEqualTo("NEED_LOCATION");
        assertThat(llmInputs).as("라우터, 위치 분석, 몸 상태 확인").hasSize(3);

        String position = "{\"latitude\": %s, \"longitude\": %s}".formatted(LATITUDE, LONGITUDE);
        send(TURN_PATHS.get(0), "내 근처에서 걸어서 10분 안에 조용히 쉴 곳", "{\"current\": %s, %s}".formatted(position, previous("REPEAT")));
        assertThat(finishedJob().path("items")).hasSize(1);
        assertThat(llmInputs).as("판정, 근거 확인, 조건 나누기, 설명만 더 불렀다").hasSize(7);

        send(TURN_PATHS.get(0), "더 넓게 찾아줘", "{\"current\": %s, %s}".formatted(position, previous("CONTEXT")));
        assertThat(finishedJob().path("location").path("applied").path("radiusMeters").asInt()).isEqualTo(1000);
        assertThat(llmInputs).hasSize(11);
        assertThat(searchedCenters).hasSize(2);
        assertNowhere(output, "");
    }

    private String previous(String use) {
        return "\"previous\": {\"jobId\": \"%s\", \"use\": \"%s\"}".formatted(latestJobId(), use);
    }

    private String latestJobId() {
        return jdbc.queryForObject("SELECT job_id::text FROM recommendation_jobs WHERE user_uid = ? ORDER BY created_at DESC LIMIT 1", String.class, userUid);
    }

    static Stream<Arguments> rejectedPositions() {
        return Map.of(
                "빈 값", "{\"latitude\": null, \"longitude\": 127.1893123}",
                "빠진 값", "{\"latitude\": 37.4711987}",
                "숫자가 아님", "{\"latitude\": \"37.4711987N\", \"longitude\": \"127.1893123E\"}",
                "깨진 숫자", "{\"latitude\": N37.4711987, \"longitude\": 127.1893123}",
                "객체가 아님", "\"37.4711987,127.1893123\"",
                "범위를 벗어남", "{\"latitude\": 137.4711987, \"longitude\": 127.1893123}",
                "순서가 바뀜", "{\"latitude\": 127.1893123, \"longitude\": 37.4711987}"
        ).entrySet().stream().flatMap(position -> TURN_PATHS.stream().map(path -> arguments(position.getKey(), path, position.getValue())));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("rejectedPositions")
    void rejectedCoordinatesLeaveNoTraceEither(
            String reason,
            String path,
            String position,
            CapturedOutput output
    ) throws Exception {
        ResponseEntity<String> rejected = send(path, position);

        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(rejected.getBody()).contains("\"code\"", "\"message\"").doesNotContain("\"trace\"", "Exception");
        assertThat(searchedCenters).isEmpty();
        assertNowhere(output, rejected.getBody());
    }

    /** 공통 오류 처리가 받지 않는 오류는 스프링의 기본 오류 응답으로 나간다. 그 응답에도 trace와 거절한 값이 없어야 한다. */
    @Test
    void theDefaultErrorResponseHidesTraceAndRejectedValue() {
        HttpHeaders unsupported = authorized();
        unsupported.setContentType(MediaType.parseMediaType("text/x37.4711987"));
        unsupported.set("Idempotency-Key", UUID.randomUUID().toString());
        ResponseEntity<String> rejected = http.postForEntity(TURN_PATHS.get(0), new HttpEntity<>("{}", unsupported), String.class);

        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(rejected.getBody()).contains("\"error\":\"Unsupported Media Type\"").doesNotContain("\"trace\"", "Exception").doesNotContain(TRACES);
    }

    @Test
    void aMalformedRequestValueIsNotEchoed() {
        ResponseEntity<String> rejected = http.exchange(
                "/api/v1/recommendation-jobs/37.4711987", HttpMethod.GET, new HttpEntity<>(authorized()), String.class);

        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(rejected.getBody()).contains("ERR_BAD_REQUEST").doesNotContain(TRACES);
    }

    private void assertNowhere(
            CapturedOutput output,
            String responses
    ) throws IOException {
        String observed = Files.readString(observations.resolve("execution.jsonl"));
        // 한 곳에서 새면 나머지도 새는지 한 번에 보이게 모두 확인한 뒤 실패시킨다.
        assertSoftly(softly -> {
            softly.assertThat(output.getAll()).as("서버 로그").doesNotContain(TRACES);
            softly.assertThat(observed).as("실행 기록 파일").doesNotContain(TRACES);
            softly.assertThat(rowsWithCoordinates()).as("DB의 모든 표").isEmpty();
            softly.assertThat(String.join("\n", llmInputs)).as("LLM 입력").doesNotContain(TRACES);
            softly.assertThat(repeatedQuestions().toString()).as("다시 쓰려고 받아 둔 답").doesNotContain(TRACES);
            softly.assertThat(responses).as("앱에 돌려준 응답").doesNotContain(TRACES);
        });
    }

    private void assertKakaoNowhere(CapturedOutput output) throws IOException {
        String observed = Files.readString(observations.resolve("execution.jsonl"));
        assertSoftly(softly -> {
            softly.assertThat(output.getAll()).as("서버 로그").doesNotContain(KAKAO_TRACES);
            softly.assertThat(observed).as("실행 기록 파일").doesNotContain(KAKAO_TRACES);
            softly.assertThat(repeatedQuestions().toString()).as("다시 쓰려고 받아 둔 답").doesNotContain(KAKAO_TRACES);
            softly.assertThat(rowsWith(KAKAO_TRACES)).as("DB의 모든 표").isEmpty();
            softly.assertThat(String.join("\n", llmInputs)).as("LLM 입력").doesNotContain(KAKAO_TRACES);
        });
    }

    private Map<String, String> repeatedQuestions() {
        return redis.keys(RedisKeyType.REPEATED_QUESTION.make("*")).stream()
                .collect(Collectors.toMap(key -> key, key -> Objects.requireNonNullElse(redis.opsForValue().get(key), "")));
    }

    private String storedResult() {
        return jdbc.queryForObject("SELECT result_payload::text FROM recommendation_jobs WHERE user_uid = ?", String.class, userUid);
    }

    private List<String> rowsWithCoordinates() {
        return rowsWith(TRACES);
    }

    /** 좌표가 든 행이 있는 표. 표 이름을 적어 두지 않고 모두 찾아, 나중에 생긴 표도 검사한다. */
    private List<String> rowsWith(List<String> traces) {
        String anyTrace = "(" + String.join("|", traces).replace(".", "\\.") + ")";
        return jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE'",
                        String.class).stream()
                .filter(table -> Boolean.TRUE.equals(jdbc.queryForObject(
                        "SELECT EXISTS (SELECT 1 FROM \"" + table + "\" stored WHERE stored::text ~ ?)", Boolean.class, anyTrace)))
                .toList();
    }

    private ResponseEntity<String> send(
            String path,
            String position
    ) {
        return send(path, "내 근처에서 걸어서 10분 안에 조용히 쉴 곳", "{\"current\": %s}".formatted(position));
    }

    private ResponseEntity<String> send(
            String path,
            String message,
            String location
    ) {
        String body = "{\"message\": \"%s\", \"location\": %s}".formatted(message, location);
        HttpHeaders headers = authorized();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        return http.postForEntity(path, new HttpEntity<>(body, headers), String.class);
    }

    private JsonNode finishedJob() throws Exception {
        String jobId = latestJobId();
        Instant deadline = Instant.now().plus(JOB_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            JsonNode job = MAPPER.readTree(http.exchange(
                    "/api/v1/recommendation-jobs/" + jobId, HttpMethod.GET, new HttpEntity<>(authorized()), String.class).getBody());
            assertThat(job.path("status").asText()).isNotEqualTo("FAILED");
            if (job.path("status").asText().equals("SUCCEEDED")) return job.path("result");
            Thread.sleep(100);
        }
        throw new AssertionError("추천 작업이 끝나지 않았습니다.");
    }

    private HttpHeaders authorized() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(tokens.createAccessToken(userUid, "USER"));
        return headers;
    }

    /** 고른 문장이 모두 조건을 말한다고 답한다. */
    private static void answerRerank(HttpExchange exchange) throws IOException {
        var response = MAPPER.createObjectNode();
        var scores = response.putArray("scores");
        MAPPER.readTree(exchange.getRequestBody()).path("texts").forEach(text -> scores.add(0.9));
        byte[] bytes = MAPPER.writeValueAsBytes(response);
        exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(HttpStatus.OK.value(), bytes.length);
        try (var stream = exchange.getResponseBody()) {
            stream.write(bytes);
        }
    }

    private static void answer(HttpExchange exchange) throws IOException {
        String input = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        llmInputs.add(exchange.getRequestURI() + "\n" + input);
        var response = MAPPER.createObjectNode().put("status", "completed");
        response.putObject("usage").put("input_tokens", 10).put("output_tokens", 10);
        response.putArray("output").addObject().put("type", "message").putArray("content").addObject()
                .put("type", "output_text")
                .put("text", llmAnswer(input, MAPPER.readTree(input).path("text").path("format").path("name").asText()));
        boolean streamed = MAPPER.readTree(input).path("stream").asBoolean();
        String reply = streamed
                ? "data: " + MAPPER.createObjectNode().put("type", "response.completed").set("response", response) + "\n\n"
                : response.toString();
        byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", streamed ? MediaType.TEXT_EVENT_STREAM_VALUE : MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(HttpStatus.OK.value(), bytes.length);
        try (var stream = exchange.getResponseBody()) {
            stream.write(bytes);
        }
    }

    private static String llmAnswer(
            String input,
            String contract
    ) {
        var named = Pattern.compile("(시험역|시험카페) 근처").matcher(input);
        if (!contract.equals("location_query_v1") || !named.find()) return ANSWERS.get(contract);
        return """
                {"semantic_query":"조용히 쉴 곳","location":{"type":"NAMED_PLACE","name":"%s","city":null},
                 "range":{"distance_meters":null,"walk_minutes":null,"travel_mode":null,"phrase":null},"exclude_place_names":[]}""".formatted(named.group(1));
    }

    private static void answerKakao(HttpExchange exchange) throws IOException {
        kakaoRequests.add(exchange.getRequestURI().getQuery());
        String name = exchange.getRequestURI().getQuery().replaceAll("query=([^&]+).*", "$1");
        byte[] bytes = KAKAO_ANSWERS.get(name).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(HttpStatus.OK.value(), bytes.length);
        try (var stream = exchange.getResponseBody()) {
            stream.write(bytes);
        }
    }

    private static String kakaoPlaces(String... places) {
        return "{\"documents\": [" + String.join(",", places) + "]}";
    }

    private static String kakaoPlace(
            String id,
            String name,
            double latitude
    ) {
        return """
                {"id":"%s","place_name":"%s","category_name":"교통비밀분류","x":"%s","y":"%s",
                 "address_name":"서울 용산구 시험비밀로 7","road_address_name":""}""".formatted(id, name, KAKAO_LONGITUDE, latitude);
    }

    /** 개발 실행에서 devtools가 켜는 기본값. devtools처럼 가장 낮은 순위로 넣어 application.properties가 이기는지 본다. */
    static final class DevtoolsDefaults implements ApplicationContextInitializer<ConfigurableApplicationContext> {

        @Override
        public void initialize(ConfigurableApplicationContext context) {
            context.getEnvironment().getPropertySources().addLast(new MapPropertySource("devtools", Map.of(
                    "server.error.include-stacktrace", "always",
                    "server.error.include-message", "always",
                    "server.error.include-binding-errors", "always",
                    "spring.mvc.log-resolved-exception", "true")));
        }
    }

    private static final class NearbySearch extends RecommendationSearchGrpc.RecommendationSearchImplBase {

        @Override
        public void recommend(
                RecommendRequest request,
                StreamObserver<RecommendResponse> observer
        ) {
            searchedCenters.add(request.getFilters().getArea().getCenter());
            observer.onNext(RecommendResponse.newBuilder()
                    .setCandidateCount(1)
                    .setRerankStatus("APPLIED")
                    .addItems(PlaceItem.newBuilder().setPlaceId(101).setRank(1).setName("A공원").setRegion("서울").setCity("용산")
                            .setLatitude(37.4721).setLongitude(127.1901).setSemanticScore(0.9)
                            .setEvidenceChunksJson("[" + chunk(MAPPER, ORIGINAL, WALK) + "]"))
                    .build());
            observer.onCompleted();
        }
    }
}
