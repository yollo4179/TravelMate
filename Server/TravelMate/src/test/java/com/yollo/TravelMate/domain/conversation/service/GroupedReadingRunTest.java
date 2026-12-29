package com.yollo.TravelMate.domain.conversation.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.place.source.tourapi.classification.LclsSystemCodeLookup;

/**
 * 저장된 질문을 5곳씩 읽는 방식에 넣어 LLM에 보낼 요청을 적는다. LLM은 부르지 않는다. 시험 스크립트가 보낸 요청과 맞대 볼 때 쓴다.
 * 입력은 SingleDecisionReplayRunTest와 같고, answer에서 조건과 장소 종류만 쓴다.
 */
@EnabledIfEnvironmentVariable(named = "READING_IN", matches = ".+")
class GroupedReadingRunTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final PlaceTypes types = new PlaceTypes(new LclsSystemCodeLookup(mapper), mapper, DecisionMethod.GROUPS_OF_5);

    @Test
    void run() throws IOException {
        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        for (String line : Files.readAllLines(Path.of(System.getenv("READING_IN")))) read(mapper.readTree(line), requests);
        Files.write(Path.of(System.getenv("READING_OUT")), requests);
    }

    private void read(
            JsonNode saved,
            List<String> requests
    ) {
        String message = saved.path("message").asText();
        LiliTurns lili = mock(LiliTurns.class);
        when(lili.answer(any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            var request = mapper.createObjectNode().put("id", saved.path("id").asText()).put("name", call.<String>getArgument(4));
            request.set("input", call.getArgument(3));
            request.set("schema", call.getArgument(5));
            requests.add(request.toString());
            if (call.getArgument(0) == LiliTurns.Stage.DECISION_CONDITIONS) return saved.path("answer");
            return mapper.readTree("{\"places\":[],\"none\":[]}");
        });
        new GroupedReading(lili, new DecisionInputs(types, mapper)).execute(
                new ConversationRequest(message, null, List.of()),
                new AppliedConditions(SingleDecisionReplayRunTest.texts(saved.path("applied")), List.of()),
                SingleDecisionReplayRunTest.evidence(saved.path("places")),
                types.spoken(types.words().keySet(), message)
        );
    }
}
