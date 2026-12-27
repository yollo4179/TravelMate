package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.pipeline.ModuleSelection;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;

/** 설정에서 고른 범위의 후기를 판정 근거에 더한다. 후기를 더 읽지 못하면 검색이 준 근거로 판정한다. */
@Component
public class JudgmentReviews {
    private static final Logger log = LoggerFactory.getLogger(JudgmentReviews.class);
    private final JudgmentReviewStrategy selected;

    public JudgmentReviews(
            List<JudgmentReviewStrategy> strategies,
            @Value("${travelmate.conversation.judgment.reviews:NEAREST}") JudgmentReviewScope scope
    ) {
        this.selected = ModuleSelection.requireOne(strategies, strategy -> strategy.supports(scope), "judgment review scope");
    }

    public ConversationTool.Result execute(
            ConversationTool.Result result,
            String query
    ) {
        try {
            return selected.execute(result, query);
        } catch (RuntimeException exception) {
            log.warn("저장된 후기 읽기 실패, 검색이 준 근거로 판정: {}", FailureCause.of(exception));
            return result;
        }
    }
}
