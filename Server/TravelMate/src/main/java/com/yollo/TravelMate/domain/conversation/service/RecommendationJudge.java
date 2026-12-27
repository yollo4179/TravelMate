package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Place;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;

import lombok.RequiredArgsConstructor;

/** 1단계: 상위 장소가 사용자의 조건에 맞는지 근거 번호로 판정받고, 최종 판정은 서버가 번호를 확인해 정한다. */
@Component
@RequiredArgsConstructor
public class RecommendationJudge {
    static final int RECOMMENDED_PLACES = 3;
    /** 바라는 점을 말하지 않았을 때 LLM이 채우는 말. 사용자가 말한 조건이 아니므로 확인하지 않는다. */
    private static final Pattern NOTHING_ASKED = Pattern.compile(
            "둘러볼 거리가? ?있(음|는 곳)|((둘러|가)?볼|갈) ?만한 (곳|데|장소|관광지|여행지)|곳|장소|관광지|여행지");
    private final LiliTurns lili;
    private final ObjectMapper mapper;

    public enum Verdict {
        MET,          // 충족
        UNMET,        // 불충족
        NO_EVIDENCE,  // 근거 없음
        CONFLICTING;  // 엇갈림. LLM이 고르지 않고, 맞다는 근거와 아니라는 근거가 함께 있으면 서버가 정한다

        static List<Verdict> answers() {
            return List.of(MET, UNMET, NO_EVIDENCE);
        }
    }

    public record Condition(
            String text,
            Verdict verdict,
            List<Sentence> supports,
            List<Sentence> opposes
    ) {
        static Condition unknown(String text) {
            return new Condition(text, Verdict.NO_EVIDENCE, List.of(), List.of());
        }
    }

    /** inconvenience는 조건과 별개로 방문에 큰 불편이 되는 문장이다. 없으면 빈 목록이다. */
    public record JudgedPlace(
            Place place,
            List<Condition> conditions,
            List<Sentence> inconvenience
    ) {
        boolean has(Verdict verdict) {
            return conditions.stream().anyMatch(condition -> condition.verdict() == verdict);
        }

        List<Condition> met() {
            return conditions.stream().filter(condition -> condition.verdict() == Verdict.MET).toList();
        }

        /** 충족한 조건만 다시 확인한 결과로 바꾼다. */
        JudgedPlace recheckedMet(UnaryOperator<Condition> recheck) {
            return new JudgedPlace(
                    place,
                    conditions.stream().map(condition -> condition.verdict() == Verdict.MET ? recheck.apply(condition) : condition).toList(),
                    inconvenience
            );
        }
    }

    /** @param checksSights 바라는 점을 말하지 않았을 때 둘러볼 거리가 있는지 확인할 것인가 */
    public List<JudgedPlace> execute(
            ConversationRequest request,
            String query,
            AppliedConditions applied,
            RecommendationEvidence evidence,
            boolean checksSights
    ) {
        // 근거 문장이 하나도 없으면 물어볼 것이 없다.
        if (evidence.isEmpty()) return evidence.places().stream().map(place -> new JudgedPlace(place, List.of(), List.of())).toList();
        var input = mapper.createObjectNode().put("message", request.message()).put("searchQuery", query);
        if (!applied.labels().isEmpty()) input.set("appliedByServer", mapper.valueToTree(applied.labels()));
        var places = input.putArray("places");
        evidence.places().stream().filter(place -> !place.sentences().isEmpty()).forEach(place -> places.add(view(mapper, place)));
        return judged(lili.answer(LiliTurns.Stage.JUDGMENT, LiliPrompts.Prompt.JUDGMENT, request, input,
                LiliTurnContract.JUDGMENT_NAME, LiliTurnContract.judgmentSchema()), applied, evidence, checksSights);
    }

    static List<JudgedPlace> judged(
            JsonNode answer,
            AppliedConditions applied,
            RecommendationEvidence evidence,
            boolean checksSights
    ) {
        // 거리와 지역은 코드가 이미 확인했다. LLM이 조건으로 적었어도 그 판정은 쓰지 않는다. 판정은 순번으로 찾으므로 자리는 남긴다.
        List<Optional<String>> conditions = StreamSupport.stream(answer.path("conditions").spliterator(), false)
                .map(condition -> applied.withoutApplied(condition.asText().strip()).filter(text -> checksSights || !isNothingAsked(text))).toList();
        // 같은 장소를 두 번 답하면 어느 쪽이 맞는지 알 수 없어 둘 다 버린다.
        Map<Long, List<JsonNode>> answers = StreamSupport.stream(answer.path("places").spliterator(), false)
                .collect(Collectors.groupingBy(place -> place.path("placeId").asLong()));
        return evidence.places().stream().map(place -> {
            var given = answers.getOrDefault(place.placeId(), List.of());
            JsonNode only = given.size() == 1 ? given.get(0) : null;
            return new JudgedPlace(
                    place,
                    IntStream.range(0, conditions.size())
                            .mapToObj(index -> conditions.get(index).map(text -> condition(text, index + 1, place, only, evidence)))
                            .flatMap(Optional::stream).toList(),
                    only == null ? List.of() : evidence.resolve(place.placeId(), ids(only.path("inconvenience"))).orElse(List.of())
            );
        }).toList();
    }

    private static Condition condition(
            String text,
            int number,
            Place place,
            JsonNode answer,
            RecommendationEvidence evidence
    ) {
        if (answer == null) return Condition.unknown(text);
        var given = StreamSupport.stream(answer.path("judgments").spliterator(), false)
                .filter(judgment -> judgment.path("condition").asInt() == number).toList();
        if (given.size() != 1) return Condition.unknown(text);
        var supports = evidence.resolve(place.placeId(), ids(given.get(0).path("supports")));
        var opposes = evidence.resolve(place.placeId(), ids(given.get(0).path("opposes")));
        if (supports.isEmpty() || opposes.isEmpty()) return Condition.unknown(text);
        var verdict = verdict(Verdict.valueOf(given.get(0).path("verdict").asText()), !supports.get().isEmpty(), !opposes.get().isEmpty());
        if (verdict == Verdict.NO_EVIDENCE) return Condition.unknown(text);
        return new Condition(text, verdict, supports.get(), opposes.get());
    }

    /** 근거 번호와 맞지 않는 답은 근거 없음이다. 양쪽 근거가 다 있으면 LLM의 답과 상관없이 엇갈림이다. */
    private static Verdict verdict(
            Verdict answered,
            boolean supported,
            boolean opposed
    ) {
        if (supported && opposed) return Verdict.CONFLICTING;
        if (answered == Verdict.MET && supported) return Verdict.MET;
        if (answered == Verdict.UNMET && opposed) return Verdict.UNMET;
        return Verdict.NO_EVIDENCE;
    }

    /** 바라는 점을 말하지 않았을 때 LLM이 채우는 말인가. */
    static boolean isNothingAsked(String condition) {
        return NOTHING_ASKED.matcher(condition).matches();
    }

    static ObjectNode view(
            ObjectMapper mapper,
            Place place
    ) {
        var node = mapper.createObjectNode().put("placeId", place.placeId()).put("name", place.name());
        node.set("sentences", sentences(mapper, place.sentences()));
        return node;
    }

    static JsonNode sentences(
            ObjectMapper mapper,
            List<Sentence> sentences
    ) {
        var array = mapper.createArrayNode();
        sentences.forEach(sentence -> array.addObject()
                .put("id", sentence.id()).put("from", sentence.kind().label()).put("text", sentence.text()));
        return array;
    }

    static List<String> texts(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).distinct().toList();
    }

    static List<Integer> ids(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asInt).toList();
    }
}
