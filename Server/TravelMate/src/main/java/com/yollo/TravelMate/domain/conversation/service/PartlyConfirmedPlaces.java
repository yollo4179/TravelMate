package com.yollo.TravelMate.domain.conversation.service;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote.Kind;
import com.yollo.TravelMate.domain.conversation.service.ConditionLevels.Level;
import com.yollo.TravelMate.domain.conversation.service.ConditionLevels.Split;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;

/** "조건은 확인하지 못한 곳"을 고른다. 확인된 곳을 고르는 일에는 끼어들지 않고, 여기서 실패하면 이 구역만 빠진다. */
@Component
public class PartlyConfirmedPlaces {
    private static final Logger log = LoggerFactory.getLogger(PartlyConfirmedPlaces.class);
    private static final int MAX_PLACES = 2;
    /** 확인된 곳이 이보다 많으면 이 구역을 보이지 않는다. */
    private static final int MAX_CONFIRMED_PLACES = 1;
    /** 장소 종류를 말하지 않았을 때, 하나를 확인하지 못해도 보여 줄 만한 조건의 수. */
    private static final int MIN_PREFERENCES_WITHOUT_TYPE = 2;
    private final ConditionLevels levels;
    private final PlaceTypes types;
    private final PlaceCardRepository cards;
    private final ObjectMapper mapper;
    private final boolean enabled;

    /** @param type 표로 확인한 장소 종류, 말하지 않았으면 null */
    record Shown(
            JudgedPlace place,
            PlaceTypes.Type type,
            PlaceNote note
    ) {}

    private record Candidate(
            JudgedPlace place,
            PlaceTypes.Type type,
            boolean excludedType
    ) {}

    public PartlyConfirmedPlaces(
            ConditionLevels levels,
            PlaceTypes types,
            PlaceCardRepository cards,
            ObjectMapper mapper,
            @Value("${travelmate.conversation.partly-confirmed.enabled:false}") boolean enabled
    ) {
        this.levels = levels;
        this.types = types;
        this.cards = cards;
        this.mapper = mapper;
        this.enabled = enabled;
    }

    /** 근거를 확인하는 동안 조건을 나누도록 먼저 부른다. 끄거나 나눌 조건이 없으면 null이다. */
    CompletableFuture<Split> start(
            String message,
            List<JudgedPlace> judged
    ) {
        List<String> conditions = judged.stream().flatMap(place -> place.conditions().stream()).map(Condition::text).distinct().toList();
        if (!enabled || conditions.isEmpty()) return null;
        try {
            return levels.start(message, conditions);
        } catch (RuntimeException exception) {
            log.warn("조건 나누기를 시작하지 못함: {}", FailureCause.of(exception));
            return null;
        }
    }

    /**
     * @param checked 근거까지 확인한 장소, 검색 순위대로
     * @param recommended 확인된 곳
     * @param hidden 앞에서 보여 줬거나 사용자가 뺀 장소
     */
    List<Shown> execute(
            CompletableFuture<Split> pending,
            List<JudgedPlace> checked,
            List<JudgedPlace> recommended,
            Collection<Long> hidden
    ) {
        if (pending == null || recommended.size() > MAX_CONFIRMED_PLACES) return List.of();
        long started = System.nanoTime();
        try {
            Split split = pending.join();
            double waitedMs = (System.nanoTime() - started) / 1_000_000.0;
            var candidates = checked.stream()
                    .filter(place -> !recommended.contains(place) && !hidden.contains(place.place().placeId())).toList();
            List<Shown> shown = select(candidates, split);
            record(waitedMs, shown);
            return shown;
        } catch (RuntimeException exception) {
            log.warn("조건은 확인하지 못한 곳을 만들지 못함: {}", FailureCause.of(exception));
            return List.of();
        }
    }

    private List<Shown> select(
            List<JudgedPlace> places,
            Split split
    ) {
        Map<Long, PlaceCard> details = cards.findByIds(places.stream().map(place -> place.place().placeId()).toList());
        return places.stream()
                .map(place -> candidate(place, split, details.get(place.place().placeId())))
                .filter(candidate -> canShow(candidate, split))
                .sorted(Comparator.comparingLong((Candidate candidate) -> confirmedPreferences(candidate.place(), split)).reversed())
                .limit(MAX_PLACES)
                .map(candidate -> new Shown(candidate.place(), candidate.type(), note(candidate, split)))
                .toList();
    }

    private Candidate candidate(
            JudgedPlace place,
            Split split,
            PlaceCard detail
    ) {
        String category = detail == null ? null : detail.sourceCategory();
        return new Candidate(
                place,
                types.confirmed(split.placeTypes(), place.place().name(), category).orElse(null),
                types.confirmed(split.excludedPlaceTypes(), place.place().name(), category).isPresent()
        );
    }

    private static boolean canShow(
            Candidate candidate,
            Split split
    ) {
        JudgedPlace place = candidate.place();
        if (candidate.excludedType() || place.has(Verdict.UNMET) || place.has(Verdict.CONFLICTING)) return false;
        if (place.conditions().stream().anyMatch(condition -> isMust(condition, split) && condition.verdict() != Verdict.MET)) return false;
        if (!split.placeTypes().isEmpty()) return candidate.type() != null;
        long preferences = place.conditions().stream().filter(condition -> !isMust(condition, split)).count();
        return preferences >= MIN_PREFERENCES_WITHOUT_TYPE && confirmedPreferences(place, split) > 0;
    }

    private static boolean isMust(
            Condition condition,
            Split split
    ) {
        return split.levels().get(condition.text()) == Level.MUST;
    }

    private static long confirmedPreferences(
            JudgedPlace place,
            Split split
    ) {
        return place.met().stream().filter(condition -> !isMust(condition, split)).count();
    }

    private PlaceNote note(
            Candidate candidate,
            Split split
    ) {
        JudgedPlace place = candidate.place();
        // "둘레길"처럼 종류만 말한 조건은 표로 확인했으므로 확인하지 못했다고 하지 않는다.
        Set<String> typeWords = Set.copyOf(split.placeTypes().stream().flatMap(type -> types.words().get(type).stream()).toList());
        var line = new PlaceNote.Line(Kind.UNVERIFIED, PartlyConfirmedLine.of(
                candidate.type() == null ? null : candidate.type().name(),
                place.met().stream().map(Condition::text).filter(text -> !typeWords.contains(text)).toList(),
                place.conditions().stream().filter(condition -> condition.verdict() == Verdict.NO_EVIDENCE)
                        .map(Condition::text).filter(text -> !typeWords.contains(text)).toList()
        ), List.of());
        // 리랭커에서 탈락한 문장은 조건에서 이미 지워져 인용되지 않는다.
        var quotes = RecommendationExplainer.quotedNotes(List.of(place)).get(0).lines().stream()
                .filter(quote -> quote.kind() != Kind.UNVERIFIED);
        return new PlaceNote(place.place().placeId(), Stream.concat(Stream.of(line), quotes).toList());
    }

    private void record(
            double waitedMs,
            List<Shown> shown
    ) {
        var event = mapper.createObjectNode().put("waitedMs", waitedMs);
        var places = event.putArray("places");
        shown.forEach(each -> places.addObject()
                .put("placeId", each.place().place().placeId())
                .put("type", each.type() == null ? null : each.type().id())
                .set("conditions", mapper.valueToTree(each.place().conditions().stream()
                        .map(condition -> Map.of("text", condition.text(), "verdict", condition.verdict())).toList())));
        ObservationContext.record(ObservationContext.Event.PARTLY_CONFIRMED, event);
    }
}
