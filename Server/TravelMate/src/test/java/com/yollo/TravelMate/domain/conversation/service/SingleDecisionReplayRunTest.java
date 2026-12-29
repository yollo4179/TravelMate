package com.yollo.TravelMate.domain.conversation.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Citation;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Kind;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Place;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.repository.PlaceContainmentRepository;
import com.yollo.TravelMate.domain.place.source.tourapi.classification.LclsSystemCodeLookup;

/**
 * 저장된 LLM의 답을 지금 코드에 다시 넣어 종류 판단, 점수, 추천을 새로 계산한다. LLM은 부르지 않는다.
 * 입력은 한 줄에 {id, message, applied, anchors, places, answer, similarTypes, needsReason}이고, DB는 읽기만 한다.
 */
@EnabledIfEnvironmentVariable(named = "DECISION_REPLAY_IN", matches = ".+")
class SingleDecisionReplayRunTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(System.getenv("PLACE_TEST_JDBC_URL")));
    private final LiliTurns lili = mock(LiliTurns.class);
    private final PlaceTypes types = new PlaceTypes(new LclsSystemCodeLookup(mapper), mapper, DecisionMethod.SINGLE_CALL);
    private final SingleDecision decision = new SingleDecision(
            List.of(new SingleCallReading(lili, new DecisionInputs(types, mapper))),
            types,
            new PlaceCardRepository(jdbc),
            new PlaceContainmentRepository(jdbc),
            mapper,
            DecisionMethod.SINGLE_CALL
    );

    @Test
    void run() throws IOException {
        List<String> decided = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of(System.getenv("DECISION_REPLAY_IN")))) decided.add(decide(mapper.readTree(line)));
        Files.write(Path.of(System.getenv("DECISION_REPLAY_OUT")), decided);
    }

    private String decide(JsonNode saved) {
        when(lili.answer(any(), any(), any(), any(), any(), any())).thenReturn(saved.path("answer"));
        List<JsonNode> events = new ArrayList<>();
        var context = ObservationContext.Context.builder().mode(ObservationContext.Mode.MOCK).phase(ObservationContext.Phase.CONVERSATION).sink(events::add).build();
        long began = System.nanoTime();
        try (var scope = ObservationContext.open(context)) {
            decision.execute(
                    new ConversationRequest(saved.path("message").asText(), null, List.of()),
                    new AppliedConditions(texts(saved.path("applied")), texts(saved.path("anchors"))),
                    evidence(saved.path("places")),
                    texts(saved.path("similarTypes")),
                    saved.path("needsReason").asBoolean()
            );
        }
        return mapper.createObjectNode().put("id", saved.path("id").asText()).put("ms", (System.nanoTime() - began) / 1e6).set("decision", events.get(0).path("payload")).toString();
    }

    static RecommendationEvidence evidence(JsonNode saved) {
        List<Place> places = stream(saved).map(place -> new Place(place.path("placeId").asLong(), place.path("name").asText(),
                stream(place.path("sentences")).map(sentence -> new Sentence(sentence.path("id").asInt(), kind(sentence.path("from").asText()),
                        new Citation(place.path("placeId").asLong(), "saved", "saved", sentence.path("text").asText()))).toList())).toList();
        return new RecommendationEvidence(places, places.stream().map(Place::sentences).flatMap(Collection::stream)
                .collect(Collectors.toMap(Sentence::id, Function.identity())));
    }

    private static Kind kind(String label) {
        return Stream.of(Kind.values()).filter(kind -> kind.label().equals(label)).findFirst().orElseThrow();
    }

    static List<String> texts(JsonNode array) {
        return stream(array).map(JsonNode::asText).toList();
    }

    private static Stream<JsonNode> stream(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }
}
