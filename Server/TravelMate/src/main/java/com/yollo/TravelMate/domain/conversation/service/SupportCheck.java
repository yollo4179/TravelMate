package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.pipeline.ModuleSelection;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;

/** 설정에서 고른 방법으로 근거를 확인한다. 그 방법이 실패하거나 늦으면 리랭커로 확인한다. */
@Component
public class SupportCheck {
    private static final Logger log = LoggerFactory.getLogger(SupportCheck.class);
    private static final SupportCheckMethod FALLBACK = SupportCheckMethod.RERANKER;
    private final SupportCheckMethod method;
    private final SupportCheckStrategy selected;
    private final SupportCheckStrategy fallback;
    private final ObjectMapper mapper;

    private record Checked(
            SupportCheckMethod used,
            List<JudgedPlace> places,
            String failure
    ) {}

    public SupportCheck(
            List<SupportCheckStrategy> strategies,
            @Value("${travelmate.conversation.judgment.support-check:RERANKER}") SupportCheckMethod method,
            ObjectMapper mapper
    ) {
        this.method = method;
        this.selected = ModuleSelection.requireOne(strategies, strategy -> strategy.supports(method), "support check");
        this.fallback = ModuleSelection.requireOne(strategies, strategy -> strategy.supports(FALLBACK), "support check fallback");
        this.mapper = mapper;
    }

    public List<JudgedPlace> execute(List<JudgedPlace> places) {
        long started = System.nanoTime();
        Checked checked = checked(places);
        record(checked, (System.nanoTime() - started) / 1_000_000.0);
        return checked.places();
    }

    private Checked checked(List<JudgedPlace> places) {
        try {
            return new Checked(method, selected.execute(places), null);
        } catch (RuntimeException exception) {
            if (selected == fallback) throw exception;
            String failure = FailureCause.of(exception);
            log.warn("근거 확인 실패, 리랭커로 확인: {}", failure);
            return new Checked(FALLBACK, fallback.execute(places), failure);
        }
    }

    private void record(
            Checked checked,
            double durationMs
    ) {
        var event = mapper.createObjectNode().put("method", method.name()).put("used", checked.used().name())
                .put("fallbackCause", checked.failure()).put("durationMs", durationMs);
        var confirmed = event.putArray("confirmed");
        checked.places().forEach(place -> place.met().forEach(condition -> confirmed.addObject()
                .put("placeId", place.place().placeId()).put("condition", condition.text())
                .set("sentenceIds", mapper.valueToTree(condition.supports().stream().map(Sentence::id).toList()))));
        ObservationContext.record(ObservationContext.Event.SUPPORT_CHECK, event);
    }
}
