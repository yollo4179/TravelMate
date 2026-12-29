package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.function.Consumer;

import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;

/** 찾은 후보에서 추천을 정해 답을 만드는 흐름. */
public interface RecommendationFlow {
    boolean supports(DecisionMethod method);

    /**
     * @param shownBefore 앞에서 보여 준 장소. "조건이 딱 확인되지는 않은 곳"에만 넣지 않는다
     * @param onSelected 설명을 기다리지 않고 먼저 보여 줄, 조건이 확인된 장소를 받는다
     * @param onConfirmed "조건이 딱 확인되지는 않은 곳"이 아직 준비되지 않았을 때, 그것만 빠진 답을 먼저 받는다
     */
    ConversationResponse execute(
            ConversationRequest request,
            String query,
            RecommendationSearch.Found found,
            AppliedConditions applied,
            List<Long> shownBefore,
            Consumer<ConversationTool.Result> onSelected,
            Consumer<ConversationResponse> onConfirmed
    );
}
