package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;

/** 후보를 LLM에게 읽혀 조건과 장소마다의 등급을 받는 방법. 답의 모양은 {@link LiliTurnContract#decisionSchema}와 같다. */
interface DecisionReading {
    boolean supports(DecisionMethod method);

    /** @param spoken 사용자의 말에 나온 장소 종류 */
    JsonNode execute(
            ConversationRequest request,
            AppliedConditions applied,
            RecommendationEvidence evidence,
            List<String> spoken
    );
}
