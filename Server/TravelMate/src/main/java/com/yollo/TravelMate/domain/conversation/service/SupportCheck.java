package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.pipeline.ModuleSelection;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;

/** 설정에서 고른 방법으로 근거를 확인한다. 실패하거나 늦어도 다른 방법으로 다시 확인하지 않는다. */
@Component
public class SupportCheck {
    private static final Logger log = LoggerFactory.getLogger(SupportCheck.class);
    private final SupportCheckMethod method;
    private final SupportCheckStrategy selected;
    private final ObjectMapper mapper;

    public SupportCheck(
            List<SupportCheckStrategy> strategies,
            @Value("${travelmate.conversation.judgment.support-check:SECOND_JUDGMENT}") SupportCheckMethod method,
            ObjectMapper mapper
    ) {
        this.method = method;
        this.selected = ModuleSelection.requireOne(strategies, strategy -> strategy.supports(method), "support check");
        this.mapper = mapper;
    }

    /** 확인을 마친 판정. 확인하지 못했으면 빈 값이다. */
    public Optional<List<JudgedPlace>> execute(List<JudgedPlace> places) {
        long started = System.nanoTime();
        try {
            List<JudgedPlace> checked = selected.execute(places);
            record(checked, null, started);
            return Optional.of(checked);
        } catch (RuntimeException exception) {
            String failure = FailureCause.of(exception);
            log.warn("근거 확인 실패, 확인된 곳 없이 답함: {}", failure);
            record(List.of(), failure, started);
            return Optional.empty();
        }
    }

    private void record(
            List<JudgedPlace> checked,
            String failure,
            long started
    ) {
        var event = mapper.createObjectNode().put("method", method.name())
                .put("failureCause", failure).put("durationMs", (System.nanoTime() - started) / 1_000_000.0);
        var confirmed = event.putArray("confirmed");
        checked.forEach(place -> place.met().forEach(condition -> confirmed.addObject()
                .put("placeId", place.place().placeId()).put("condition", condition.text())
                .set("sentenceIds", mapper.valueToTree(condition.supports().stream().map(Sentence::id).toList()))));
        ObservationContext.record(ObservationContext.Event.SUPPORT_CHECK, event);
    }
}
