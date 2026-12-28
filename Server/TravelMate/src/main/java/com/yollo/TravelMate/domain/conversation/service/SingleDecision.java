package com.yollo.TravelMate.domain.conversation.service;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Place;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.data.internal.PlaceContainment;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.repository.PlaceContainmentRepository;

import lombok.RequiredArgsConstructor;

/**
 * 조건 나누기와 장소마다의 등급을 LLM 호출 한 번으로 받는다. LLM은 등급만 고르고 점수, 순서, 추천할 곳은 코드가 정한다.
 * 문 닫은 곳과 다른 지역은 검색에서 이미 빠졌다.
 */
@Component
@RequiredArgsConstructor
public class SingleDecision {
    private static final Pattern GRADE = Pattern.compile("(\\d)(\\p{Upper})([\\d,]+)");
    private final LiliTurns lili;
    private final PlaceTypes types;
    private final PlaceCardRepository cards;
    private final PlaceContainmentRepository containments;
    private final ObjectMapper mapper;

    /** 찾는 종류가 이 장소와 맞는 방식과 그 점수. */
    enum TypeMatch {
        NOT_ASKED(0),
        ITSELF(20),
        INSIDE(15),
        /** "비슷한 곳 보기"를 골라 말한 종류 대신 찾은 곳. */
        SIMILAR(20),
        DIFFERENT(0);

        private final int points;

        TypeMatch(int points) {
            this.points = points;
        }
    }

    /** 추천했거나 추천하지 않은 까닭. */
    enum Outcome {
        RECOMMENDED,
        LOWER_RANKED,
        /** LLM이 답에 적지 않았거나 두 번 적었다. */
        NOT_READ,
        EXCLUDED_TYPE,
        DIFFERENT_TYPE,
        OPPOSED,
        CORE_UNKNOWN,
        REQUIRED_UNKNOWN,
        /** 몸 상태를 말한 질문에서 볼거리를 말한 글을 인용할 수 없다. */
        NO_REASON
    }

    /** @param promoted 핵심도 꼭 필요한 조건도 없어 수식어에서 옮겨 왔는가 */
    record Asked(
            int number,
            String text,
            DecisionRole role,
            boolean promoted
    ) {}

    record Graded(
            Asked asked,
            ConditionGrade grade,
            List<Sentence> sentences
    ) {}

    /**
     * @param type 맞은 종류의 이름. 종류를 말하지 않았으면 null
     * @param typeSentences 종류를 말한 문장. 이름, 분류, 포함 관계 표로 확인했으면 비어 있다
     * @param insideFact 포함 관계 표에 적힌 원문. 표로 확인하지 않았으면 null
     */
    record Read(
            Place place,
            TypeMatch match,
            String type,
            List<Sentence> typeSentences,
            String insideFact,
            List<Graded> conditions,
            double score,
            Outcome outcome
    ) {
        long confirmedRequired() {
            return conditions.stream().filter(each -> each.asked().role() == DecisionRole.REQUIRED && each.grade() == ConditionGrade.DIRECT).count();
        }

        private Read as(Outcome decided) {
            return new Read(place, match, type, typeSentences, insideFact, conditions, score, decided);
        }
    }

    /**
     * @param conditions 장소 종류 말고 사용자가 바란 조건
     * @param askedTypes 사용자가 말한, 표에 있는 종류
     * @param similarTypes 말한 종류와 비슷한 종류
     * @param places 추천할 곳, 보여 줄 순서대로
     */
    record Decided(
            List<String> conditions,
            List<String> askedTypes,
            List<String> excludedTypes,
            List<String> similarTypes,
            List<Read> places
    ) {}

    /** @param unlisted 표에 없는 종류를 말한 조건. 종류를 말하지 않았거나 표에 있으면 비어 있다 */
    private record Question(
            List<Asked> conditions,
            List<Asked> unlisted,
            List<String> placeTypes,
            List<String> excludedPlaceTypes
    ) {
        private boolean asks(DecisionRole role) {
            return conditions.stream().anyMatch(condition -> condition.role() == role);
        }
    }

    /**
     * @param similarTypes "비슷한 곳 보기"를 골랐으면 말한 종류 대신 볼 종류, 아니면 빈 목록
     * @param needsReason 종류만 맞는 곳은 추천하지 않을 것인가
     */
    Decided execute(
            ConversationRequest request,
            AppliedConditions applied,
            RecommendationEvidence evidence,
            List<String> similarTypes,
            boolean needsReason
    ) {
        if (evidence.isEmpty()) return new Decided(List.of(), List.of(), List.of(), List.of(), List.of());
        List<String> spoken = types.spoken(types.words().keySet(), request.message());
        JsonNode answer = lili.answer(
                LiliTurns.Stage.DECISION,
                LiliPrompts.Prompt.DECISION,
                request,
                input(request.message(), applied, evidence, spoken),
                LiliTurnContract.DECISION_NAME,
                LiliTurnContract.decisionSchema(spoken)
        );
        Question question = question(answer, applied);
        List<Read> read = ranked(read(answer, question, evidence, similarTypes, needsReason));
        record(answer, question, read);
        return new Decided(
                question.conditions().stream().map(Asked::text).toList(),
                question.placeTypes(),
                question.excludedPlaceTypes(),
                types.similar(question.placeTypes(), question.excludedPlaceTypes()),
                read.stream().filter(place -> place.outcome() == Outcome.RECOMMENDED).toList()
        );
    }

    private JsonNode input(
            String message,
            AppliedConditions applied,
            RecommendationEvidence evidence,
            List<String> spoken
    ) {
        var input = mapper.createObjectNode().put("message", message);
        if (!applied.labels().isEmpty()) input.set("appliedByServer", mapper.valueToTree(applied.labels()));
        var table = input.putObject("placeTypeTable");
        spoken.forEach(id -> table.putObject(id).set("words", mapper.valueToTree(types.words().get(id))));
        var places = input.putArray("places");
        evidence.places().stream().filter(place -> !place.sentences().isEmpty()).forEach(place -> places.add(RecommendationJudge.view(mapper, place)));
        return input;
    }

    private static Question question(
            JsonNode answer,
            AppliedConditions applied
    ) {
        List<JsonNode> conditions = stream(answer.path("conditions")).toList();
        List<Asked> all = IntStream.range(0, conditions.size())
                .mapToObj(index -> applied.withoutApplied(conditions.get(index).path("text").asText().strip())
                        .map(text -> new Asked(index + 1, text, DecisionRole.valueOf(conditions.get(index).path("role").asText()), false)))
                .flatMap(Optional::stream)
                .toList();
        List<Asked> wishes = all.stream().filter(condition -> condition.role() != DecisionRole.PLACE_TYPE).toList();
        boolean onlyModifiers = wishes.stream().allMatch(condition -> condition.role() == DecisionRole.MODIFIER);
        List<String> placeTypes = RecommendationJudge.texts(answer.path("placeTypes"));
        return new Question(
                // 바람이 수식어뿐이면 그것이 이 질문의 핵심이다. 꼭 필요한 조건이 있으면 그것이 추천 자격을 정한다.
                onlyModifiers ? wishes.stream().map(condition -> new Asked(condition.number(), condition.text(), DecisionRole.CORE, true)).toList() : wishes,
                placeTypes.isEmpty() ? all.stream().filter(condition -> condition.role() == DecisionRole.PLACE_TYPE).toList() : List.of(),
                placeTypes,
                RecommendationJudge.texts(answer.path("excludedPlaceTypes"))
        );
    }

    private List<Read> read(
            JsonNode answer,
            Question question,
            RecommendationEvidence evidence,
            List<String> similarTypes,
            boolean needsReason
    ) {
        // 같은 장소를 두 번 답하면 어느 쪽이 맞는지 알 수 없어 둘 다 버린다.
        Map<Long, List<JsonNode>> answers = Stream.concat(
                stream(answer.path("places")),
                stream(answer.path("none")).map(id -> mapper.createObjectNode().put("placeId", id.asLong()))
        ).collect(Collectors.groupingBy(place -> place.path("placeId").asLong()));
        List<Long> placeIds = evidence.places().stream().map(Place::placeId).toList();
        Map<Long, PlaceCard> details = cards.findByIds(placeIds);
        Map<Long, List<PlaceContainment>> contained = containments.findFound(
                placeIds, types.insideOk(question.placeTypes()).stream().map(PlaceTypes.Type::id).toList());
        return evidence.places().stream().map(place -> {
            List<JsonNode> given = answers.getOrDefault(place.placeId(), List.of());
            JsonNode only = given.size() == 1 ? given.get(0) : mapper.createObjectNode();
            var typed = typed(place, only, details.get(place.placeId()), question, evidence,
                    contained.getOrDefault(place.placeId(), List.of()), similarTypes);
            List<Graded> conditions = question.conditions().stream().map(condition -> graded(condition, only, place, evidence)).toList();
            var scored = new Read(place, typed.match(), typed.type(), typed.typeSentences(), typed.insideFact(), conditions, typed.match().points + score(conditions), Outcome.LOWER_RANKED);
            return given.size() == 1 ? scored.as(outcome(scored, question, details.get(place.placeId()), needsReason)) : scored.as(Outcome.NOT_READ);
        }).toList();
    }

    private Outcome outcome(
            Read place,
            Question question,
            PlaceCard detail,
            boolean needsReason
    ) {
        if (types.confirmed(question.excludedPlaceTypes(), place.place().name(), category(detail)).isPresent()) return Outcome.EXCLUDED_TYPE;
        if (place.match() == TypeMatch.DIFFERENT) return Outcome.DIFFERENT_TYPE;
        // 핵심이 없으면 수식어도 반대일 때 추천하지 않는다.
        if (place.conditions().stream().anyMatch(each -> each.grade() == ConditionGrade.OPPOSED
                && (each.asked().role().mustNotBeOpposed() || !question.asks(DecisionRole.CORE)))) return Outcome.OPPOSED;
        if (question.asks(DecisionRole.CORE)) return supports(place, DecisionRole.CORE) ? Outcome.LOWER_RANKED : Outcome.CORE_UNKNOWN;
        if (question.asks(DecisionRole.REQUIRED)) return supports(place, DecisionRole.REQUIRED) ? Outcome.LOWER_RANKED : Outcome.REQUIRED_UNKNOWN;
        return needsReason ? Outcome.NO_REASON : Outcome.LOWER_RANKED;
    }

    private static boolean supports(
            Read place,
            DecisionRole role
    ) {
        return place.conditions().stream().anyMatch(each -> each.asked().role() == role && each.grade().supports());
    }

    /** 확인된 꼭 필요한 조건, 점수 순서로 세운다. 정렬은 같은 값의 차례를 지키므로 마지막에는 검색 순위가 남는다. */
    private static List<Read> ranked(List<Read> places) {
        List<Read> sorted = places.stream()
                .sorted(Comparator.comparing((Read place) -> place.outcome() != Outcome.LOWER_RANKED)
                        .thenComparing(Comparator.comparingLong(Read::confirmedRequired).thenComparingDouble(Read::score).reversed()))
                .toList();
        return IntStream.range(0, sorted.size())
                .mapToObj(index -> index < RecommendationJudge.RECOMMENDED_PLACES && sorted.get(index).outcome() == Outcome.LOWER_RANKED
                        ? sorted.get(index).as(Outcome.RECOMMENDED) : sorted.get(index))
                .toList();
    }

    private static double score(List<Graded> conditions) {
        return points(conditions, DecisionRole.CORE).average().orElse(0)
                + points(conditions, DecisionRole.REQUIRED).sum()
                + points(conditions, DecisionRole.MODIFIER).sum();
    }

    private static IntStream points(
            List<Graded> conditions,
            DecisionRole role
    ) {
        return conditions.stream().filter(each -> each.asked().role() == role).mapToInt(each -> role.points(each.grade()));
    }

    private record Typed(
            TypeMatch match,
            String type,
            List<Sentence> typeSentences,
            String insideFact
    ) {
        private Typed(
                TypeMatch match,
                String type
        ) {
            this(match, type, List.of(), null);
        }
    }

    /** 표에 있는 종류는 이름, 분류, 미리 읽어 둔 포함 관계로, 표에 없는 종류는 그렇다고 직접 말하는 문장으로만 확인한다. */
    private Typed typed(
            Place place,
            JsonNode answer,
            PlaceCard detail,
            Question question,
            RecommendationEvidence evidence,
            List<PlaceContainment> contained,
            List<String> similarTypes
    ) {
        if (question.placeTypes().isEmpty() && question.unlisted().isEmpty()) return new Typed(TypeMatch.NOT_ASKED, null);
        Optional<PlaceTypes.Type> itself = types.confirmed(question.placeTypes(), place.name(), category(detail));
        if (itself.isPresent()) return new Typed(TypeMatch.ITSELF, itself.get().name());
        Optional<Graded> said = question.unlisted().stream().map(condition -> graded(condition, answer, place, evidence))
                .filter(graded -> graded.grade() == ConditionGrade.DIRECT).findFirst();
        if (said.isPresent()) return new Typed(TypeMatch.ITSELF, said.get().asked().text(), said.get().sentences(), null);
        Optional<Typed> found = types.insideOk(question.placeTypes()).stream()
                .flatMap(type -> contained.stream().filter(fact -> fact.placeType().equals(type.id()))
                        .map(fact -> new Typed(TypeMatch.INSIDE, type.name(), List.of(), fact.evidenceText())))
                .findFirst();
        if (found.isPresent()) return found.get();
        List<Sentence> inside = evidence.resolve(place.placeId(), RecommendationJudge.ids(answer.path("inside"))).orElse(List.of());
        if (!inside.isEmpty() && !question.unlisted().isEmpty()) {
            return new Typed(TypeMatch.INSIDE, question.unlisted().stream().map(Asked::text).collect(Collectors.joining("·")), inside, null);
        }
        return types.confirmed(similarTypes, place.name(), category(detail))
                .map(type -> new Typed(TypeMatch.SIMILAR, type.name()))
                .orElseGet(() -> new Typed(TypeMatch.DIFFERENT, null));
    }

    private static String category(PlaceCard detail) {
        return detail == null ? null : detail.sourceCategory();
    }

    /** 없는 번호나 다른 장소의 문장이 하나라도 섞였거나 한 조건에 등급을 둘 적었으면 모름으로 본다. */
    private static Graded graded(
            Asked condition,
            JsonNode answer,
            Place place,
            RecommendationEvidence evidence
    ) {
        List<Matcher> given = stream(answer.path("grades")).map(grade -> GRADE.matcher(grade.asText())).filter(Matcher::matches)
                .filter(grade -> Integer.parseInt(grade.group(1)) == condition.number()).toList();
        if (given.size() != 1) return new Graded(condition, ConditionGrade.UNKNOWN, List.of());
        Matcher grade = given.get(0);
        return evidence.resolve(place.placeId(), Pattern.compile(",").splitAsStream(grade.group(3)).map(Integer::valueOf).toList())
                .map(sentences -> new Graded(condition, ConditionGrade.of(grade.group(2).charAt(0)), sentences))
                .orElseGet(() -> new Graded(condition, ConditionGrade.UNKNOWN, List.of()));
    }

    /** 어디서 틀렸는지 나중에 가릴 수 있게 LLM의 답과 코드가 매긴 점수, 고르거나 뺀 까닭을 함께 남긴다. */
    private void record(
            JsonNode answer,
            Question question,
            List<Read> read
    ) {
        var event = mapper.createObjectNode();
        event.set("answer", answer);
        var conditions = event.putArray("conditions");
        question.conditions().forEach(condition -> conditions.addObject().put("number", condition.number()).put("text", condition.text())
                .put("role", condition.role().name()).put("promoted", condition.promoted()));
        var places = event.putArray("places");
        read.forEach(each -> {
            var place = places.addObject().put("placeId", each.place().placeId()).put("outcome", each.outcome().name())
                    .put("score", each.score()).put("typeMatch", each.match().name()).put("type", each.type());
            place.set("typeSentenceIds", ids(each.typeSentences()));
            var grades = place.putArray("grades");
            each.conditions().forEach(condition -> grades.addObject().put("number", condition.asked().number())
                    .put("grade", condition.grade().name()).set("sentenceIds", ids(condition.sentences())));
        });
        ObservationContext.record(ObservationContext.Event.DECISION, event);
    }

    private JsonNode ids(List<Sentence> sentences) {
        return mapper.valueToTree(sentences.stream().map(Sentence::id).toList());
    }

    private static Stream<JsonNode> stream(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false);
    }
}
