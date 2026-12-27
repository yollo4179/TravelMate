package com.yollo.TravelMate.domain.conversation.service;

import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;

public interface JudgmentReviewStrategy {
    boolean supports(JudgmentReviewScope scope);

    /** 장소와 순서는 그대로 두고, 판정에 쓸 근거만 정한 결과를 돌려준다. */
    ConversationTool.Result execute(
            ConversationTool.Result result,
            String query
    );
}
