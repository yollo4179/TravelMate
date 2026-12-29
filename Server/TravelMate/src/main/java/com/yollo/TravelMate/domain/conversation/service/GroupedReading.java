package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Place;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;

/** 조건을 먼저 한 번 나누고, 같은 조건으로 장소를 검색 순위대로 5곳씩 나누어 함께 묻는다. 다시 묻지 않고, 한 묶음이라도 실패하면 전체가 실패한다. */
@Component
@RequiredArgsConstructor
class GroupedReading implements DecisionReading {
    private static final int GROUP_SIZE = 5;
    private final LiliTurns lili;
    private final DecisionInputs inputs;
    private final ExecutorService calls = Executors.newCachedThreadPool();

    @PreDestroy
    void shutdown() {
        calls.shutdownNow();
    }

    @Override
    public boolean supports(DecisionMethod method) {
        return method == DecisionMethod.GROUPS_OF_5;
    }

    @Override
    public JsonNode execute(
            ConversationRequest request,
            AppliedConditions applied,
            RecommendationEvidence evidence,
            List<String> spoken
    ) {
        ObjectNode conditions = conditions(request, applied, spoken).deepCopy();
        List<Place> places = DecisionInputs.readable(evidence);
        var context = ObservationContext.capture();
        List<CompletableFuture<JsonNode>> groups = IntStream.iterate(0, start -> start < places.size(), start -> start + GROUP_SIZE)
                .mapToObj(start -> places.subList(start, Math.min(start + GROUP_SIZE, places.size())))
                .map(group -> CompletableFuture.supplyAsync(() -> {
                    try (var scope = ObservationContext.open(context)) {
                        return onlyGiven(grades(request, applied, conditions, group), group);
                    }
                }, calls))
                .toList();
        var read = conditions.putArray("places");
        var none = conditions.putArray("none");
        groups.stream().map(GroupedReading::joined).forEach(group -> {
            group.path("places").forEach(read::add);
            group.path("none").forEach(none::add);
        });
        return conditions;
    }

    private JsonNode conditions(
            ConversationRequest request,
            AppliedConditions applied,
            List<String> spoken
    ) {
        var input = inputs.question(request.message(), applied);
        inputs.addTypeTable(input, spoken);
        return lili.answer(
                LiliTurns.Stage.DECISION_CONDITIONS,
                LiliPrompts.Prompt.DECISION_CONDITIONS,
                request,
                input,
                LiliTurnContract.DECISION_CONDITIONS_NAME,
                LiliTurnContract.decisionConditionsSchema(spoken)
        );
    }

    private JsonNode grades(
            ConversationRequest request,
            AppliedConditions applied,
            JsonNode conditions,
            List<Place> group
    ) {
        var input = inputs.question(request.message(), applied);
        var numbered = input.putArray("conditions");
        conditions.path("conditions").forEach(condition -> numbered.addObject().put("number", numbered.size())
                .put("text", condition.path("text").asText()).put("role", condition.path("role").asText()));
        input.set("placeTypes", conditions.path("placeTypes"));
        inputs.addPlaces(input, group);
        return lili.answer(
                LiliTurns.Stage.DECISION_GRADES,
                LiliPrompts.Prompt.DECISION_GRADES,
                request,
                input,
                LiliTurnContract.DECISION_GRADES_NAME,
                LiliTurnContract.decisionGradesSchema(group.size())
        );
    }

    /** 이 묶음에 주지 않은 장소를 답하면 버린다. 두면 다른 묶음의 답과 겹쳐 둘 다 못 쓰게 된다. */
    private static JsonNode onlyGiven(
            JsonNode answer,
            List<Place> group
    ) {
        Set<Long> given = group.stream().map(Place::placeId).collect(Collectors.toSet());
        ObjectNode kept = ((ObjectNode) answer).objectNode();
        var places = kept.putArray("places");
        var none = kept.putArray("none");
        answer.path("places").forEach(place -> {
            if (given.contains(place.path("placeId").asLong())) places.add(place);
        });
        answer.path("none").forEach(placeId -> {
            if (given.contains(placeId.asLong())) none.add(placeId);
        });
        return kept;
    }

    /** 실패한 까닭을 화면의 말과 기록에 쓰므로 감싼 예외를 벗긴다. */
    private static JsonNode joined(CompletableFuture<JsonNode> group) {
        try {
            return group.join();
        } catch (CompletionException exception) {
            if (exception.getCause() instanceof RuntimeException cause) throw cause;
            throw exception;
        }
    }
}
