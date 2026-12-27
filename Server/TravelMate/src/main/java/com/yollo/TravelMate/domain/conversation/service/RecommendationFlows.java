package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.pipeline.ModuleSelection;

/** 설정에서 고른 흐름 하나. */
@Component
public class RecommendationFlows {
    private final RecommendationFlow selected;

    public RecommendationFlows(
            List<RecommendationFlow> flows,
            @Value("${travelmate.conversation.decision:STAGED}") DecisionMethod method
    ) {
        this.selected = ModuleSelection.requireOne(flows, flow -> flow.supports(method), "recommendation flow");
    }

    RecommendationFlow selected() {
        return selected;
    }
}
