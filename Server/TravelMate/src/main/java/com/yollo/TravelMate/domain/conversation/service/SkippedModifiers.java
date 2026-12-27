package com.yollo.TravelMate.domain.conversation.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.service.ConditionRoles.Role;
import com.yollo.TravelMate.domain.conversation.service.ConditionRoles.Roles;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;

/**
 * 종류, 핵심 목적, 못 가게 되는 조건이 확인됐으면 수식어를 확인하지 못했어도 추천한다.
 * 모두 확인된 곳을 고르는 일에는 끼어들지 않고, 여기서 실패하면 모두 확인된 곳만 남는다.
 */
@Component
public class SkippedModifiers {
    private static final Logger log = LoggerFactory.getLogger(SkippedModifiers.class);
    /** 조건이 하나면 그것이 핵심 목적이라 건너뛸 것이 없다. */
    private static final int MIN_CONDITIONS = 2;
    private final ConditionRoles roles;
    private final PlaceTypes types;
    private final PlaceCardRepository cards;
    private final RetriedCalls calls;
    private final ObjectMapper mapper;
    private final boolean enabled;

    /**
     * @param place 하나만 맞으면 되는 것 가운데 확인하지 못한 쪽은 뺀 판정
     * @param unchecked 확인하지 못했다고 카드에 적을 말. 비어 있을 수 있다
     */
    record Passed(
            JudgedPlace place,
            List<String> unchecked
    ) {}

    public SkippedModifiers(
            ConditionRoles roles,
            PlaceTypes types,
            PlaceCardRepository cards,
            RetriedCalls calls,
            ObjectMapper mapper,
            @Value("${travelmate.conversation.skip-modifiers.enabled:false}") boolean enabled
    ) {
        this.roles = roles;
        this.types = types;
        this.cards = cards;
        this.calls = calls;
        this.mapper = mapper;
        this.enabled = enabled;
    }

    /**
     * @param checked 근거 확인까지 마친 판정, 검색 순위대로
     * @param confirmed 모두 확인돼 이미 추천한 곳
     * @param limit 더 채울 자리
     */
    List<Passed> execute(
            String message,
            List<JudgedPlace> checked,
            Collection<JudgedPlace> confirmed,
            int limit
    ) {
        List<String> conditions = checked.stream().flatMap(place -> place.conditions().stream()).map(Condition::text).distinct().toList();
        List<JudgedPlace> candidates = checked.stream()
                .filter(place -> !confirmed.contains(place) && place.has(Verdict.MET))
                .filter(place -> !hasOpposite(place) || ConditionRoles.saysOr(message)).toList();
        if (!enabled || limit <= 0 || conditions.size() < MIN_CONDITIONS || candidates.isEmpty()) return List.of();
        long started = System.nanoTime();
        try {
            Roles given = calls.start(() -> roles.execute(message, conditions)).join();
            List<Passed> passed = given.hasPurpose() ? passed(candidates, given, limit) : List.of();
            record(given, passed, (System.nanoTime() - started) / 1_000_000.0);
            return passed;
        } catch (RuntimeException exception) {
            log.warn("조건의 이름표를 붙이지 못해 모두 확인된 곳만 추천함: {}", FailureCause.of(exception));
            return List.of();
        }
    }

    private List<Passed> passed(
            List<JudgedPlace> candidates,
            Roles given,
            int limit
    ) {
        Map<Long, PlaceCard> details = cards.findByIds(candidates.stream().map(place -> place.place().placeId()).toList());
        return candidates.stream()
                .filter(place -> isSpokenType(place, given, details.get(place.place().placeId())))
                .map(place -> withoutOtherChoices(place, given.anyOf()))
                .filter(place -> isEnough(place, given.byCondition()))
                .limit(limit)
                .map(place -> new Passed(place, unchecked(place, given)))
                .toList();
    }

    private boolean isSpokenType(
            JudgedPlace place,
            Roles given,
            PlaceCard detail
    ) {
        String name = place.place().name();
        String category = detail == null ? null : detail.sourceCategory();
        if (types.confirmed(given.excludedPlaceTypes(), name, category).isPresent()) return false;
        return given.placeTypes().isEmpty() || types.confirmed(given.placeTypes(), name, category).isPresent();
    }

    /** "A나 B"에서 하나가 확인됐으면 나머지는 말하지 않은 조건으로 본다. */
    private static JudgedPlace withoutOtherChoices(
            JudgedPlace place,
            List<Set<String>> anyOf
    ) {
        Set<String> met = place.met().stream().map(Condition::text).collect(Collectors.toSet());
        Set<String> notNeeded = anyOf.stream().filter(group -> group.stream().anyMatch(met::contains))
                .flatMap(Collection::stream).filter(condition -> !met.contains(condition)).collect(Collectors.toSet());
        return new JudgedPlace(
                place.place(),
                place.conditions().stream().filter(condition -> !notNeeded.contains(condition.text())).toList(),
                place.inconvenience()
        );
    }

    private static boolean isEnough(
            JudgedPlace place,
            Map<String, Role> roles
    ) {
        return !hasOpposite(place) && place.conditions().stream().allMatch(condition -> condition.verdict() == Verdict.MET
                || roles.get(condition.text()) == Role.MODIFIER || roles.get(condition.text()) == Role.PLACE_TYPE);
    }

    private static boolean hasOpposite(JudgedPlace place) {
        return place.has(Verdict.UNMET) || place.has(Verdict.CONFLICTING);
    }

    private static List<String> unchecked(
            JudgedPlace place,
            Roles given
    ) {
        return place.conditions().stream().filter(condition -> condition.verdict() == Verdict.NO_EVIDENCE)
                .map(Condition::text).filter(condition -> given.byCondition().get(condition) == Role.MODIFIER)
                .map(condition -> sentence(condition, given.labels().get(condition))).distinct().toList();
    }

    private static String sentence(
            String condition,
            String label
    ) {
        return label.endsWith("지") ? label + "는 확인하지 못했어" : "확인하지 못했어: " + condition;
    }

    private void record(
            Roles given,
            List<Passed> passed,
            double durationMs
    ) {
        var event = mapper.createObjectNode().put("durationMs", durationMs);
        event.set("roles", mapper.valueToTree(given));
        var places = event.putArray("passed");
        passed.forEach(each -> places.addObject().put("placeId", each.place().place().placeId())
                .set("unchecked", mapper.valueToTree(each.unchecked())));
        ObservationContext.record(ObservationContext.Event.SKIPPED_MODIFIERS, event);
    }
}
