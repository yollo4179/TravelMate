package com.yollo.TravelMate.domain.conversation.service;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.conversation.service.ConditionRoles.Role;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Place;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;

import lombok.RequiredArgsConstructor;

/**
 * 조건 나누기, 조건마다의 근거, 추천 순서를 LLM 호출 한 번으로 받는다. 다시 판정하지 않고,
 * 코드로 확인할 수 있는 사실(문장 번호, 장소 종류)만 확인한다. 문 닫은 곳과 다른 지역은 검색에서 이미 빠졌다.
 */
@Component
@RequiredArgsConstructor
public class SingleDecision {
    private final LiliTurns lili;
    private final PlaceTypes types;
    private final PlaceCardRepository cards;
    private final ObjectMapper mapper;

    /**
     * @param conditions 장소 종류 말고 사용자가 바란 조건
     * @param places 추천할 곳, 보여 줄 순서대로
     */
    record Decided(
            List<String> conditions,
            List<Picked> places
    ) {}

    /** @param type 이름이나 분류로 확인한 장소 종류, 말하지 않았으면 null */
    record Picked(
            JudgedPlace place,
            PlaceTypes.Type type
    ) {}

    /** @param byNumber LLM이 매긴 번호마다의 조건. 코드가 따로 확인하는 조건은 들어 있지 않다 */
    private record Asked(
            Map<Integer, String> byNumber,
            Set<String> blockers,
            List<String> placeTypes,
            List<String> excludedPlaceTypes
    ) {}

    /** @param needsReason 종류만 맞는 곳은 추천하지 않을 것인가 */
    Decided execute(
            ConversationRequest request,
            AppliedConditions applied,
            RecommendationEvidence evidence,
            boolean needsReason
    ) {
        if (evidence.isEmpty()) return new Decided(List.of(), List.of());
        List<String> spoken = types.spoken(types.words().keySet(), request.message());
        var input = mapper.createObjectNode().put("message", request.message());
        if (!applied.labels().isEmpty()) input.set("appliedByServer", mapper.valueToTree(applied.labels()));
        input.set("placeTypeTable", mapper.valueToTree(types.words().entrySet().stream().filter(entry -> spoken.contains(entry.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (first, second) -> first, LinkedHashMap::new))));
        var places = input.putArray("places");
        evidence.places().stream().filter(place -> !place.sentences().isEmpty()).forEach(place -> places.add(RecommendationJudge.view(mapper, place)));
        JsonNode answer = lili.answer(
                LiliTurns.Stage.DECISION,
                LiliPrompts.Prompt.DECISION,
                request,
                input,
                LiliTurnContract.DECISION_NAME,
                LiliTurnContract.decisionSchema(spoken)
        );
        Decided decided = decided(answer, applied, evidence, needsReason);
        record(answer, decided);
        return decided;
    }

    private Decided decided(
            JsonNode answer,
            AppliedConditions applied,
            RecommendationEvidence evidence,
            boolean needsReason
    ) {
        Asked asked = asked(answer, applied, needsReason);
        Map<Long, Place> given = evidence.places().stream().collect(Collectors.toMap(Place::placeId, Function.identity()));
        // 같은 장소를 두 번 답하면 어느 쪽이 맞는지 알 수 없어 둘 다 버린다.
        Map<Long, List<JsonNode>> answers = StreamSupport.stream(answer.path("places").spliterator(), false)
                .collect(Collectors.groupingBy(place -> place.path("placeId").asLong(), LinkedHashMap::new, Collectors.toList()));
        Map<Long, PlaceCard> details = cards.findByIds(answers.keySet());
        List<Picked> picked = answers.entrySet().stream()
                .filter(entry -> given.containsKey(entry.getKey()) && entry.getValue().size() == 1)
                .map(entry -> judged(given.get(entry.getKey()), entry.getValue().get(0).path("evidence"), asked, evidence))
                .filter(place -> !place.has(Verdict.UNMET) && !place.has(Verdict.CONFLICTING))
                .filter(place -> place.has(Verdict.MET) || place.conditions().isEmpty() && !needsReason)
                .flatMap(place -> withSpokenType(place, asked, details.get(place.place().placeId())).stream())
                // 정렬은 같은 값의 차례를 지키므로 마지막에는 LLM이 적은 순서가 남는다.
                .sorted(Comparator.<Picked>comparingInt(each -> each.place().met().size())
                        .thenComparingLong(each -> each.place().met().stream().filter(condition -> asked.blockers().contains(condition.text())).count())
                        .reversed())
                .limit(RecommendationJudge.RECOMMENDED_PLACES)
                .toList();
        return new Decided(List.copyOf(asked.byNumber().values()), picked);
    }

    private static Asked asked(
            JsonNode answer,
            AppliedConditions applied,
            boolean checksSights
    ) {
        List<JsonNode> conditions = StreamSupport.stream(answer.path("conditions").spliterator(), false).toList();
        List<String> placeTypes = RecommendationJudge.texts(answer.path("placeTypes"));
        Map<Integer, String> byNumber = new LinkedHashMap<>();
        IntStream.range(0, conditions.size())
                // 말한 종류가 표에 있으면 이름이나 분류로 확인한다. 표에 없으면 근거 문장이 있어야 한다.
                .filter(index -> role(conditions.get(index)) != Role.PLACE_TYPE || placeTypes.isEmpty())
                .forEach(index -> applied.withoutApplied(conditions.get(index).path("text").asText().strip())
                        .filter(text -> checksSights || !RecommendationJudge.isNothingAsked(text))
                        .ifPresent(text -> byNumber.put(index + 1, text)));
        return new Asked(
                byNumber,
                byNumber.entrySet().stream().filter(entry -> role(conditions.get(entry.getKey() - 1)) == Role.BLOCKER).map(Map.Entry::getValue).collect(Collectors.toSet()),
                placeTypes,
                RecommendationJudge.texts(answer.path("excludedPlaceTypes"))
        );
    }

    private static Role role(JsonNode condition) {
        return Role.valueOf(condition.path("role").asText());
    }

    private static JudgedPlace judged(
            Place place,
            JsonNode answers,
            Asked asked,
            RecommendationEvidence evidence
    ) {
        return new JudgedPlace(place, asked.byNumber().entrySet().stream().map(condition -> {
            List<JsonNode> given = StreamSupport.stream(answers.spliterator(), false)
                    .filter(each -> each.path("condition").asInt() == condition.getKey()).toList();
            List<Sentence> supports = sentences(place, given, "supports", evidence);
            List<Sentence> opposes = sentences(place, given, "opposes", evidence);
            if (supports.isEmpty() && opposes.isEmpty()) return Condition.unknown(condition.getValue());
            Verdict verdict = opposes.isEmpty() ? Verdict.MET : supports.isEmpty() ? Verdict.UNMET : Verdict.CONFLICTING;
            return new Condition(condition.getValue(), verdict, supports, opposes);
        }).toList(), List.of());
    }

    /** 없는 번호나 다른 장소의 문장이 하나라도 섞인 근거는 버린다. */
    private static List<Sentence> sentences(
            Place place,
            List<JsonNode> given,
            String side,
            RecommendationEvidence evidence
    ) {
        return given.stream().flatMap(each -> evidence.resolve(place.placeId(), RecommendationJudge.ids(each.path(side))).stream())
                .flatMap(List::stream).distinct().toList();
    }

    private Optional<Picked> withSpokenType(
            JudgedPlace place,
            Asked asked,
            PlaceCard detail
    ) {
        String name = place.place().name();
        String category = detail == null ? null : detail.sourceCategory();
        if (types.confirmed(asked.excludedPlaceTypes(), name, category).isPresent()) return Optional.empty();
        Optional<PlaceTypes.Type> type = types.confirmed(asked.placeTypes(), name, category);
        return asked.placeTypes().isEmpty() || type.isPresent() ? Optional.of(new Picked(place, type.orElse(null))) : Optional.empty();
    }

    /** 어디서 틀렸는지 나중에 가릴 수 있게 LLM의 답과 코드가 고른 결과를 함께 남긴다. */
    private void record(
            JsonNode answer,
            Decided decided
    ) {
        var event = mapper.createObjectNode();
        event.set("answer", answer);
        var places = event.putArray("places");
        decided.places().forEach(picked -> {
            var place = places.addObject().put("placeId", picked.place().place().placeId()).put("type", picked.type() == null ? null : picked.type().id());
            var conditions = place.putArray("conditions");
            picked.place().conditions().forEach(condition -> conditions.addObject().put("text", condition.text()).put("verdict", condition.verdict().name())
                    .set("sentenceIds", mapper.valueToTree(condition.supports().stream().map(Sentence::id).toList())));
        });
        ObservationContext.record(ObservationContext.Event.DECISION, event);
    }
}
