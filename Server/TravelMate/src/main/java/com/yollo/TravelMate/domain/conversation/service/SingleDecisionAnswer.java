package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote.Kind;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;
import com.yollo.TravelMate.domain.conversation.service.SingleDecision.Decided;
import com.yollo.TravelMate.domain.conversation.service.SingleDecision.Picked;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;

import lombok.RequiredArgsConstructor;

/** 한 번에 정한 추천을 목록 하나로 보인다. 카드에는 확인한 것과 못 찾은 것을 모두 적고, 설명은 원문 인용으로 대신한다. */
@Component
@RequiredArgsConstructor
public class SingleDecisionAnswer implements RecommendationFlow {
    private static final Logger log = LoggerFactory.getLogger(SingleDecisionAnswer.class);
    private static final int DECISION_ONLY = 1;
    private final JudgmentReviews reviews;
    private final SingleDecision decision;
    private final RecommendationAnswer answers;

    @Override
    public boolean supports(DecisionMethod method) {
        return method == DecisionMethod.SINGLE_CALL;
    }

    @Override
    public ConversationResponse execute(
            ConversationRequest request,
            String query,
            RecommendationSearch.Found found,
            AppliedConditions applied,
            List<Long> shownBefore,
            Consumer<ConversationTool.Result> onSelected,
            Consumer<ConversationResponse> onConfirmed
    ) {
        var empty = answers.withoutCandidates(found);
        if (empty.isPresent()) return empty.get();
        var result = found.prepared().result();
        Decided decided;
        try {
            var evidence = RecommendationEvidence.of(reviews.execute(result, query), found.unusableSentences(), DecisionMethod.SINGLE_CALL.candidates());
            decided = decision.execute(request, applied, evidence, found.walkableOnly());
        } catch (Exception exception) {
            // 다시 묻지 않는다. 조건에 맞는지 모르는 장소를 추천으로 내보내지도 않는다.
            log.warn("추천을 정하지 못함: {}", FailureCause.of(exception));
            return answers.withoutDecision(result, found, exception);
        }
        var places = decided.places().stream().map(Picked::place).toList();
        var selection = new RecommendationSelection(
                decided.conditions(),
                places,
                places.stream().collect(Collectors.toMap(place -> place.place().placeId(), SingleDecisionAnswer::notFound)),
                List.of()
        );
        return answers.selected(result, found, selection, decided.places().stream().map(SingleDecisionAnswer::note).toList(), DECISION_ONLY);
    }

    private static PlaceNote note(Picked picked) {
        JudgedPlace place = picked.place();
        Stream<String> type = Stream.ofNullable(picked.type()).map(PlaceTypes.Type::name);
        return new PlaceNote(place.place().placeId(), Stream.of(
                PartlyConfirmedPlaces.line(Kind.CONFIRMED, "확인: ", Stream.concat(type, place.met().stream().map(Condition::text))),
                PartlyConfirmedPlaces.line(Kind.UNVERIFIED, "못 찾음: ", notFound(place).stream()),
                place.met().stream().flatMap(condition -> condition.supports().stream()).distinct().map(sentence -> PartlyConfirmedPlaces.quoted(Kind.REASON, sentence))
        ).flatMap(lines -> lines).toList());
    }

    private static List<String> notFound(JudgedPlace place) {
        return place.conditions().stream().filter(condition -> condition.verdict() == Verdict.NO_EVIDENCE).map(Condition::text).toList();
    }
}
