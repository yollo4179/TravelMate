package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationIntent;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Citation;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Termination;
import com.yollo.TravelMate.domain.conversation.data.DialogueCut;
import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.place.location.LocationSearchStatus;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;

import lombok.RequiredArgsConstructor;

/** 판정 후 설명: 근거에 번호 붙이기 → 조건 판정 → 맞지 않는 장소 빼기 → 남은 장소만 설명하기. */
@Component
@RequiredArgsConstructor
public class RecommendationAnswer {
    private static final Logger log = LoggerFactory.getLogger(RecommendationAnswer.class);
    private static final int JUDGMENT_ONLY = 1;
    private static final int JUDGMENT_AND_EXPLANATION = 2;
    private final RecommendationJudge judge;
    private final RecommendationExplainer explainer;
    private final ConversationAnswerRenderer renderer;
    private final PlaceCoverageService coverage;
    private final ObjectMapper mapper;

    /** onSelected는 설명을 기다리지 않고 먼저 보여 줄, 판정을 통과한 장소를 받는다. */
    public ConversationResponse execute(
            ConversationRequest request,
            String query,
            ConversationEvidencePreparation.Prepared prepared,
            AppliedConditions applied,
            Consumer<ConversationTool.Result> onSelected
    ) {
        boolean searched = prepared.result() != null && prepared.result().type() == ResultType.PLACES;
        List<JudgedPlace> judged;
        try {
            judged = searched ? judge.execute(request, query, applied, RecommendationEvidence.of(prepared.result())) : List.of();
        } catch (Exception exception) {
            log.warn("추천 판정 실패: {}", FailureCause.of(exception));
            // 판정하지 못한 장소를 추천으로 내보내지 않도록 설명 없이 검색 결과만 상위 3곳까지 보여 준다.
            var unjudged = searched ? cards(prepared.result(), top(prepared.result())) : prepared.result();
            return renderer.liliFallback(unjudged, LiliTurns.termination(exception), JUDGMENT_ONLY, List.of());
        }
        var places = RecommendationJudge.recommended(judged);
        var selected = searched ? cards(prepared.result(), places.stream().map(place -> place.place().placeId()).collect(Collectors.toSet()))
                : prepared.result();
        if (!judged.isEmpty() && places.isEmpty()) {
            return answer(selected, List.of(), LiliFixedLines.line(LiliFixedLines.Line.NO_PLACE_MEETS_CONDITIONS), JUDGMENT_ONLY);
        }
        onSelected.accept(selected);
        try {
            var explanation = explainer.execute(request, facts(request, query,
                    new ConversationEvidencePreparation.Prepared(prepared.state(), prepared.source(), selected)), places, coverage.current());
            return answer(selected, explanation.notes(), explanation.talk(), JUDGMENT_AND_EXPLANATION);
        } catch (Exception exception) {
            log.warn("추천 설명 실패: {}", FailureCause.of(exception));
            // 판정은 끝났으므로 LiLi의 말 없이도 원문 인용으로 이유와 주의를 알린다.
            return renderer.liliFallback(selected, LiliTurns.termination(exception), JUDGMENT_AND_EXPLANATION, List.of())
                    .toBuilder().placeNotes(RecommendationExplainer.quotedNotes(places)).build();
        }
    }

    /** 위치로 찾은 결과에 적용한 기준을 붙인다. 장소가 부족하면 넓힐지 묻고, 넓히는 것은 사용자에게 맡긴다. */
    public ConversationResponse located(
            ConversationResponse answered,
            LocationGuide guide
    ) {
        var response = answered.toBuilder().location(guide);
        if (guide.widerRadiusMeters() == null) return response.build();
        return response.dialogue(Stream.concat(
                answered.dialogue().stream(),
                Stream.of(widen(LiliFixedLines.Line.FEW_RESULTS_WIDEN, guide))
        ).toList()).build();
    }

    /** 위치 때문에 찾지 못했거나 범위 안에 장소가 없을 때. LLM을 부르지 않는다. */
    public ConversationResponse withoutPlaces(LocationGuide guide) {
        var cut = withoutPlacesLine(guide);
        return renderer.dialogue(null, ConversationIntent.RECOMMENDATION, List.of(), List.of(cut), List.of(),
                Termination.COMPLETED, 0, List.of()).toBuilder().location(guide).build();
    }

    private DialogueCut withoutPlacesLine(LocationGuide guide) {
        if (guide.status() == LocationSearchStatus.OUTSIDE_COVERAGE) return LiliFixedLines.outsideCoverage(coverage.current().regionLabels());
        return guide.widerRadiusMeters() == null
                ? LiliFixedLines.line(guide.status())
                : widen(LiliFixedLines.Line.NO_RESULTS_WIDEN, guide);
    }

    private static DialogueCut widen(
            LiliFixedLines.Line line,
            LocationGuide guide
    ) {
        return LiliFixedLines.filled(line, Map.of("range", guide.range(), "wider", guide.widerRange()));
    }

    private ConversationResponse answer(
            ConversationTool.Result selected,
            List<PlaceNote> notes,
            DialogueCut talk,
            int modelTurns
    ) {
        List<Citation> citations = notes.stream().flatMap(note -> note.lines().stream())
                .flatMap(line -> line.citations().stream()).distinct().toList();
        return renderer.dialogue(selected, ConversationIntent.RECOMMENDATION, citations, List.of(talk), List.of(),
                Termination.COMPLETED, modelTurns, List.of()).toBuilder().placeNotes(notes).build();
    }

    private ObjectNode facts(
            ConversationRequest request,
            String query,
            ConversationEvidencePreparation.Prepared prepared
    ) {
        var facts = mapper.createObjectNode().put("searchQuery", query).put("searchState", prepared.state().name());
        facts.set("searchContext", mapper.valueToTree(request.searchContext()));
        facts.set("executionFacts", mapper.valueToTree(RecommendationExecutionFacts.execute(request, prepared)));
        // Without it LiLi told users to switch the search to areas the data does not hold.
        var covered = coverage.current();
        if (covered.known()) facts.set("searchCoverage", mapper.valueToTree(covered.facts()));
        return facts;
    }

    private static Set<Long> top(ConversationTool.Result result) {
        return StreamSupport.stream(result.publicData().spliterator(), false).limit(RecommendationJudge.RECOMMENDED_PLACES)
                .map(card -> card.path("placeId").asLong()).collect(Collectors.toSet());
    }

    private ConversationTool.Result cards(
            ConversationTool.Result result,
            Set<Long> placeIds
    ) {
        var kept = mapper.createArrayNode();
        result.publicData().forEach(card -> {
            if (placeIds.contains(card.path("placeId").asLong())) kept.add(card);
        });
        return ConversationTool.Result.builder().type(result.type()).publicData(kept)
                .modelData(result.modelData()).sources(result.sources()).build();
    }
}
