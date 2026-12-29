package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;

import lombok.RequiredArgsConstructor;

/** 조건 나누기와 모든 장소의 등급을 한 번에 묻는다. */
@Component
@RequiredArgsConstructor
class SingleCallReading implements DecisionReading {
    private final LiliTurns lili;
    private final DecisionInputs inputs;

    @Override
    public boolean supports(DecisionMethod method) {
        return method == DecisionMethod.SINGLE_CALL;
    }

    @Override
    public JsonNode execute(
            ConversationRequest request,
            AppliedConditions applied,
            RecommendationEvidence evidence,
            List<String> spoken
    ) {
        var input = inputs.question(request.message(), applied);
        inputs.addTypeTable(input, spoken);
        inputs.addPlaces(input, DecisionInputs.readable(evidence));
        return lili.answer(
                LiliTurns.Stage.DECISION,
                LiliPrompts.Prompt.DECISION,
                request,
                input,
                LiliTurnContract.DECISION_NAME,
                LiliTurnContract.decisionSchema(spoken)
        );
    }
}
