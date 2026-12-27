package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;

@Component
public class NoSupportCheck implements SupportCheckStrategy {
    @Override
    public boolean supports(SupportCheckMethod method) {
        return method == SupportCheckMethod.NONE;
    }

    @Override
    public List<JudgedPlace> execute(List<JudgedPlace> places) {
        return places;
    }
}
