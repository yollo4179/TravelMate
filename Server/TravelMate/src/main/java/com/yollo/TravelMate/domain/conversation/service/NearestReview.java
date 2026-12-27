package com.yollo.TravelMate.domain.conversation.service;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;

@Component
public class NearestReview implements JudgmentReviewStrategy {
    @Override
    public boolean supports(JudgmentReviewScope scope) {
        return scope == JudgmentReviewScope.NEAREST;
    }

    @Override
    public ConversationTool.Result execute(
            ConversationTool.Result result,
            String query
    ) {
        return result;
    }
}
