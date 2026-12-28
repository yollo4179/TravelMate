package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.pipeline.ModuleSelection;

/** 설정에서 고른 흐름 하나. */
@Component
public class RecommendationFlows {
    private final RecommendationFlow selected;
    private final DecisionMethod method;

    public RecommendationFlows(
            List<RecommendationFlow> flows,
            @Value("${travelmate.conversation.decision:STAGED}") DecisionMethod method
    ) {
        this.selected = ModuleSelection.requireOne(flows, flow -> flow.supports(method), "recommendation flow");
        this.method = method;
    }

    /** 추천할 곳이 없을 때 고를 다음 검색을 보일 것인가. 옛 흐름은 확인 안 된 곳을 따로 보인다. */
    boolean offersNextSearches() {
        return method == DecisionMethod.SINGLE_CALL;
    }

    RecommendationFlow selected() {
        return selected;
    }
}
