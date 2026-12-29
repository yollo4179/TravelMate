package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationIntent;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.AccessGuide;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Citation;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.PartlyConfirmed;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Termination;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Unconfirmed;
import com.yollo.TravelMate.domain.conversation.data.DialogueCut;
import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.place.location.LocationSearchStatus;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;

import lombok.RequiredArgsConstructor;

/** 판정 후 설명: 근거에 번호 붙이기 → 조건 판정 → 근거가 조건을 말하는지 확인 → 모두 확인된 곳만 고르기 → 고른 곳만 설명하기. */
@Component
@RequiredArgsConstructor
public class RecommendationAnswer implements RecommendationFlow {
    private static final Logger log = LoggerFactory.getLogger(RecommendationAnswer.class);
    private static final AccessGuide ACCESS_GUIDE = new AccessGuide("열린관광 모두의 여행", "https://access.visitkorea.or.kr", false);
    private static final AccessGuide BODY_GUIDE = new AccessGuide(ACCESS_GUIDE.label(), ACCESS_GUIDE.url(), true);
    private static final int JUDGMENT_ONLY = 1;
    private static final int JUDGMENT_AND_EXPLANATION = 2;
    private final JudgmentReviews reviews;
    private final RecommendationJudge judge;
    private final SupportCheck supports;
    private final SkippedModifiers skippedModifiers;
    private final PartlyConfirmedPlaces partlyConfirmed;
    private final RecommendationExplainer explainer;
    private final ConversationAnswerRenderer renderer;
    private final PlaceCoverageService coverage;
    private final ObjectMapper mapper;

    @Override
    public boolean supports(DecisionMethod method) {
        return method == DecisionMethod.STAGED;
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
        var empty = withoutCandidates(found);
        if (empty.isPresent()) return empty.get();
        var result = found.prepared().result();
        List<JudgedPlace> judged;
        Optional<List<JudgedPlace>> supported;
        Optional<CompletableFuture<ConditionLevels.Split>> levels;
        try {
            judged = judge.execute(request, query, applied, RecommendationEvidence.of(reviews.execute(result, query), found.unusableSentences()), found.walkableOnly());
            // 좁혀 찾은 곳은 이유를 인용할 수 있는 곳만 남긴 뒤에야 새 구역이 필요한지 안다.
            levels = found.walkableOnly() ? Optional.empty() : partlyConfirmed.start(request.message(), judged);
            supported = supports.execute(judged);
        } catch (Exception exception) {
            log.warn("추천 판정 실패: {}", FailureCause.of(exception));
            return withoutDecision(result, found, exception);
        }
        // 근거를 확인하지 못했으면 충족한 조건이 하나도 없는 것으로 보고, 추천 대신 확실하지 않은 곳으로만 보인다.
        var checked = supported.orElseGet(() -> judged.stream().map(place -> place.recheckedMet(condition -> Condition.unknown(condition.text()))).toList());
        // 몸 상태를 말했으면 어느 구역이든 볼거리를 말한 글을 인용할 수 있는 곳만 보인다.
        var allConfirmed = RecommendationSelection.of(found.walkableOnly() ? checked.stream().filter(place -> !place.met().isEmpty()).toList() : checked);
        if (!allConfirmed.recommended().isEmpty()) onSelected.accept(cards(result, allConfirmed.recommended()));
        // 몸 상태를 말한 질문은 다닐 수 있다고 적힌 곳만 엄하게 고르므로 확인하지 못한 것을 넘기지 않는다.
        var selection = found.walkableOnly() ? allConfirmed : allConfirmed.with(skippedModifiers.execute(
                request.message(),
                checked,
                allConfirmed.recommended(),
                allConfirmed.left()
        ));
        if (supported.isPresent() && found.walkableOnly() && selection.recommended().size() <= PartlyConfirmedPlaces.MAX_CONFIRMED_PLACES) levels = partlyConfirmed.start(request.message(), judged);
        var guide = guide(found, selection);
        var selected = cards(result, selection.recommended());
        if (!selection.unchecked().isEmpty()) onSelected.accept(selected);
        // 설명을 만드는 동안 함께 찾아 기다리는 시간을 줄인다.
        var partly = partlyConfirmed.execute(
                supported.isPresent() ? levels : Optional.empty(),
                judged,
                checked,
                selection.recommended(),
                hidden(request, shownBefore),
                found.unusableSentences(),
                !found.walkableOnly()
        );
        var confirmed = explained(request, query, found, selection, selected, lines(found, selection, guide)).toBuilder()
                .location(guide)
                .unconfirmed(unconfirmed(result, selection.unconfirmed()))
                .accessGuide(found.walkableOnly() && selection.recommended().isEmpty() ? ACCESS_GUIDE : null)
                .build();
        if (supported.isEmpty()) return found.walkableOnly() ? confirmed : withPartly(confirmed, result, partlyConfirmed.withoutCheck(judged, hidden(request, shownBefore)));
        partly.filter(pending -> !pending.isDone()).ifPresent(pending -> onConfirmed.accept(confirmed));
        return withPartly(confirmed, result, partlyConfirmed.shown(partly).stream()
                .filter(shown -> !found.walkableOnly() || !shown.place().met().isEmpty()).toList());
    }

    /** 정할 후보가 없을 때의 답. 후보가 있으면 빈 값이다. */
    Optional<ConversationResponse> withoutCandidates(RecommendationSearch.Found found) {
        var result = found.prepared().result();
        if (result == null || result.type() != ResultType.PLACES) return Optional.of(withoutJudgment(result, LiliFixedLines.Line.SEARCH_FAILED));
        if (!result.publicData().isEmpty()) return Optional.empty();
        return Optional.of(found.walkableOnly()
                ? withoutJudgment(result, LiliFixedLines.Line.NO_WALKABLE_PLACE).toBuilder().accessGuide(ACCESS_GUIDE).build()
                : withoutJudgment(result, LiliFixedLines.Line.NO_RESULTS));
    }

    /** 조건에 맞는지 모르는 장소를 추천으로 내보내지 않는다. */
    ConversationResponse withoutDecision(
            ConversationTool.Result result,
            RecommendationSearch.Found found,
            Exception exception
    ) {
        return renderer.liliFallback(cards(result, List.of()), LiliTurns.termination(exception), JUDGMENT_ONLY, List.of()).toBuilder()
                .location(found.location() == null ? null : found.location().withoutWider()).build();
    }

    /** 카드에 적을 글까지 정해진 추천. LLM을 더 부르지 않는다. */
    ConversationResponse selected(
            ConversationTool.Result result,
            RecommendationSearch.Found found,
            RecommendationSelection selection,
            List<PlaceNote> notes,
            int modelTurns
    ) {
        var guide = guide(found, selection);
        return answer(cards(result, selection.recommended()), notes, lines(found, selection, guide), modelTurns).toBuilder()
                .location(guide)
                .accessGuide(found.walkableOnly() && selection.recommended().isEmpty() ? ACCESS_GUIDE : null)
                .build();
    }

    /** 3곳을 다 채웠으면 넓힐 까닭이 없다. 모자라도 넓히는 것은 사용자가 고른다. */
    private static LocationGuide guide(
            RecommendationSearch.Found found,
            RecommendationSelection selection
    ) {
        return found.location() != null && selection.isFull() ? found.location().withoutWider() : found.location();
    }

    private static List<DialogueCut> lines(
            RecommendationSearch.Found found,
            RecommendationSelection selection,
            LocationGuide guide
    ) {
        if (!found.walkableOnly()) return RecommendationLines.execute(selection, guide);
        if (selection.recommended().isEmpty()) return List.of(LiliFixedLines.line(LiliFixedLines.Line.NO_WALKABLE_PLACE));
        return Stream.concat(
                RecommendationLines.execute(selection, guide).stream(),
                Stream.of(LiliFixedLines.line(LiliFixedLines.Line.WALKABLE_CHECK_AGAIN))
        ).toList();
    }

    private static List<Long> hidden(
            ConversationRequest request,
            List<Long> shownBefore
    ) {
        if (request.searchContext() == null) return shownBefore;
        return Stream.concat(shownBefore.stream(), request.searchContext().excludePlaceIds().stream()).toList();
    }

    /** 확인된 곳이 없으면 새 구역을 LiLi의 말로 알리고, 구역에는 같은 문장을 또 두지 않는다. */
    private ConversationResponse withPartly(
            ConversationResponse confirmed,
            ConversationTool.Result result,
            List<PartlyConfirmedPlaces.Shown> shown
    ) {
        if (shown.isEmpty()) return confirmed;
        var line = LiliFixedLines.line(LiliFixedLines.Line.PARTLY_CONFIRMED);
        // 못 찾았다는 말과 찾아볼 누리집은 새 구역이 있어도 지우지 않는다.
        if (!confirmed.items().isEmpty() || confirmed.accessGuide() != null) return confirmed.toBuilder().partlyConfirmed(partly(result, shown, line)).build();
        return confirmed.toBuilder().message(line.text()).emotion(line.emotion()).dialogue(List.of(line))
                .partlyConfirmed(partly(result, shown, null)).build();
    }

    private PartlyConfirmed partly(
            ConversationTool.Result result,
            List<PartlyConfirmedPlaces.Shown> shown,
            DialogueCut line
    ) {
        return new PartlyConfirmed(
                ConversationResponse.itemsOf(result.type(), cards(result, shown.stream().map(PartlyConfirmedPlaces.Shown::place).toList()).publicData()),
                shown.stream().map(PartlyConfirmedPlaces.Shown::note).toList(),
                line
        );
    }

    private ConversationResponse explained(
            ConversationRequest request,
            String query,
            RecommendationSearch.Found found,
            RecommendationSelection selection,
            ConversationTool.Result selected,
            List<DialogueCut> lines
    ) {
        var places = selection.recommended();
        if (!RecommendationExplainer.hasFacts(places)) return answer(selected, withUnchecked(RecommendationExplainer.quotedNotes(places), selection), lines, JUDGMENT_ONLY);
        try {
            var prepared = found.prepared();
            var notes = explainer.execute(request, facts(request, query,
                    new ConversationEvidencePreparation.Prepared(prepared.state(), prepared.source(), selected)), places);
            return answer(selected, withUnchecked(notes, selection), lines, JUDGMENT_AND_EXPLANATION);
        } catch (Exception exception) {
            log.warn("추천 설명 실패: {}", FailureCause.of(exception));
            // 판정은 끝났으므로 원문 인용으로 이유와 주의를 알린다.
            return answer(selected, withUnchecked(RecommendationExplainer.quotedNotes(places), selection), lines, JUDGMENT_AND_EXPLANATION)
                    .toBuilder().termination(LiliTurns.termination(exception)).build();
        }
    }

    /** 확인하지 못한 수식어를 정해진 말로 바꿔 적는다. 종류는 이름이나 분류로 확인했으므로 적지 않는다. */
    private static List<PlaceNote> withUnchecked(
            List<PlaceNote> notes,
            RecommendationSelection selection
    ) {
        return notes.stream().map(note -> selection.unchecked().containsKey(note.placeId()) ? new PlaceNote(note.placeId(), Stream.concat(
                note.lines().stream().filter(line -> line.kind() != PlaceNote.Kind.UNVERIFIED),
                selection.unchecked().get(note.placeId()).stream().map(text -> new PlaceNote.Line(PlaceNote.Kind.UNVERIFIED, text, List.of()))
        ).toList()) : note).toList();
    }

    /** 이미 받은 판정과 원문 인용만으로 만들어 두어, 사용자가 보겠다고 할 때 LLM을 다시 부르지 않는다. */
    private Unconfirmed unconfirmed(
            ConversationTool.Result result,
            List<JudgedPlace> places
    ) {
        if (places.isEmpty()) return null;
        return new Unconfirmed(
                ConversationResponse.itemsOf(result.type(), cards(result, places).publicData()),
                RecommendationExplainer.quotedNotes(places),
                LiliFixedLines.line(LiliFixedLines.Line.UNCONFIRMED_SHOWN)
        );
    }

    private ConversationResponse withoutJudgment(
            ConversationTool.Result result,
            LiliFixedLines.Line line
    ) {
        return answer(result, List.of(), List.of(LiliFixedLines.line(line)), 0);
    }

    /** 위치 때문에 찾지 못했거나 범위 안에 장소가 없을 때. LLM을 부르지 않는다. */
    public ConversationResponse withoutPlaces(
            LocationGuide guide,
            boolean walkableOnly
    ) {
        boolean noWalkable = walkableOnly && guide.status() == LocationSearchStatus.NO_RESULTS;
        var cut = noWalkable
                ? LiliFixedLines.line(LiliFixedLines.Line.NO_WALKABLE_PLACE)
                : withoutPlacesLine(guide);
        return renderer.dialogue(null, ConversationIntent.RECOMMENDATION, List.of(), List.of(cut), List.of(),
                Termination.COMPLETED, 0, List.of()).toBuilder().location(guide).accessGuide(noWalkable ? ACCESS_GUIDE : null).build();
    }

    /** 몸 상태를 말한 질문. 맞는 곳인지 확인할 수 없어 장소 대신 확인할 누리집을 알린다. */
    public ConversationResponse bodyGuide() {
        return renderer.dialogue(null, ConversationIntent.RECOMMENDATION, List.of(), List.of(LiliFixedLines.line(LiliFixedLines.Line.BODY_GUIDE)),
                List.of(), Termination.COMPLETED, 0, List.of()).toBuilder().accessGuide(BODY_GUIDE).build();
    }

    private DialogueCut withoutPlacesLine(LocationGuide guide) {
        if (guide.status() == LocationSearchStatus.OUTSIDE_COVERAGE) return LiliFixedLines.outsideCoverage(coverage.current().regionLabels());
        return guide.widerRadiusMeters() == null
                ? LiliFixedLines.line(guide.status())
                : LiliFixedLines.filled(LiliFixedLines.Line.NO_RESULTS_WIDEN, Map.of("range", guide.range(), "wider", guide.widerRange()));
    }

    private ConversationResponse answer(
            ConversationTool.Result selected,
            List<PlaceNote> notes,
            List<DialogueCut> lines,
            int modelTurns
    ) {
        List<Citation> citations = notes.stream().flatMap(note -> note.lines().stream())
                .flatMap(line -> line.citations().stream()).distinct().toList();
        return renderer.dialogue(selected, ConversationIntent.RECOMMENDATION, citations, lines, List.of(),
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

    /** 카드는 고른 순서대로 담는다. */
    private ConversationTool.Result cards(
            ConversationTool.Result result,
            List<JudgedPlace> places
    ) {
        Map<Long, JsonNode> found = StreamSupport.stream(result.publicData().spliterator(), false)
                .collect(Collectors.toMap(card -> card.path("placeId").asLong(), Function.identity(), (first, second) -> first));
        var kept = mapper.createArrayNode().addAll(places.stream().map(place -> found.get(place.place().placeId())).toList());
        return ConversationTool.Result.builder().type(result.type()).publicData(kept)
                .modelData(result.modelData()).sources(result.sources()).build();
    }
}
