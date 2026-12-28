package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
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
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.SingleDecision.Decided;
import com.yollo.TravelMate.domain.conversation.service.SingleDecision.Graded;
import com.yollo.TravelMate.domain.conversation.service.SingleDecision.Read;
import com.yollo.TravelMate.domain.conversation.service.SingleDecision.TypeMatch;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;

import lombok.RequiredArgsConstructor;

/** 한 번에 정한 추천을 목록 하나로 보인다. 카드에는 조건마다 얼마나 확인했는지를 LLM이 고른 원문과 함께 적는다. */
@Component
@RequiredArgsConstructor
public class SingleDecisionAnswer implements RecommendationFlow {
    private static final Logger log = LoggerFactory.getLogger(SingleDecisionAnswer.class);
    private static final int DECISION_ONLY = 1;
    private static final char FIRST_SYLLABLE = '가';
    private static final int FINAL_CONSONANTS = 28;
    private final JudgmentReviews reviews;
    private final SingleDecision decision;
    private final RecommendationAnswer answers;
    private final PlaceTypes types;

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
            decided = decision.execute(request, applied, evidence, found.similarTypes(), found.walkableOnly());
        } catch (Exception exception) {
            // 다시 묻지 않는다. 조건에 맞는지 모르는 장소를 추천으로 내보내지도 않는다.
            log.warn("추천을 정하지 못함: {}", FailureCause.of(exception));
            return answers.withoutDecision(result, found, exception);
        }
        var selection = new RecommendationSelection(
                decided.conditions(),
                decided.places().stream().map(place -> new JudgedPlace(place.place(), List.of(), List.of())).toList(),
                decided.places().stream().collect(Collectors.toMap(place -> place.place().placeId(), SingleDecisionAnswer::notConfirmed)),
                List.of()
        );
        var answered = answers.selected(result, found, selection, decided.places().stream().map(place -> note(place, decided)).toList(), DECISION_ONLY);
        if (decided.places().isEmpty()) return answered.toBuilder().nextSearches(SearchOptions.similar(decided.similarTypes())).build();
        return decided.places().stream().anyMatch(place -> place.match() == TypeMatch.SIMILAR) ? withSimilarLine(answered) : answered;
    }

    private static ConversationResponse withSimilarLine(ConversationResponse answered) {
        var line = LiliFixedLines.line(LiliFixedLines.Line.SIMILAR_FOUND);
        return answered.toBuilder().message(line.text()).emotion(line.emotion())
                .dialogue(Stream.concat(Stream.of(line), answered.dialogue().stream()).toList()).build();
    }

    private static List<String> notConfirmed(Read place) {
        return place.conditions().stream().filter(condition -> condition.grade() != ConditionGrade.DIRECT).map(condition -> condition.asked().text()).toList();
    }

    /** 틀리면 못 가는 조건을 확인하지 못했으면 다른 말보다 먼저 알린다. */
    private PlaceNote note(
            Read place,
            Decided decided
    ) {
        List<Graded> required = place.conditions().stream().filter(condition -> condition.asked().role() == DecisionRole.REQUIRED).toList();
        List<Graded> others = place.conditions().stream().filter(condition -> condition.asked().role() != DecisionRole.REQUIRED).toList();
        Stream<String> type = place.match() == TypeMatch.ITSELF ? Stream.of(place.type()) : Stream.empty();
        return new PlaceNote(place.place().placeId(), Stream.of(
                PartlyConfirmedPlaces.line(Kind.UNVERIFIED, "꼭 확인하세요. 확인하지 못했어요: ", texts(required, ConditionGrade.UNKNOWN)),
                graded(required, ConditionGrade.WEAK, "일부만 확인됨: ", Kind.UNCERTAIN),
                placeType(place, decided),
                PartlyConfirmedPlaces.line(Kind.CONFIRMED, "확인했어요: ", Stream.concat(type, texts(place.conditions(), ConditionGrade.DIRECT))),
                Stream.concat(
                        place.match() == TypeMatch.ITSELF ? place.typeSentences().stream() : Stream.empty(),
                        place.conditions().stream().filter(condition -> condition.grade() == ConditionGrade.DIRECT).flatMap(condition -> condition.sentences().stream())
                ).distinct().map(sentence -> PartlyConfirmedPlaces.quoted(Kind.REASON, sentence)),
                graded(others, ConditionGrade.WEAK, "비슷한 말이 있어요: ", Kind.UNCERTAIN),
                graded(others, ConditionGrade.OPPOSED, "그렇지 않다는 말이 있어요: ", Kind.CAUTION),
                PartlyConfirmedPlaces.line(Kind.UNVERIFIED, "확인하지 못했어요: ", texts(others, ConditionGrade.UNKNOWN))
        ).flatMap(lines -> lines).toList());
    }

    private static Stream<String> texts(
            List<Graded> conditions,
            ConditionGrade grade
    ) {
        return conditions.stream().filter(condition -> condition.grade() == grade).map(condition -> condition.asked().text());
    }

    /** 어느 조건에 대한 문장인지 알 수 있게 조건마다 한 줄로 쓴다. 서버가 말을 지어내지 않고 원문을 그대로 붙인다. */
    private static Stream<PlaceNote.Line> graded(
            List<Graded> conditions,
            ConditionGrade grade,
            String title,
            Kind kind
    ) {
        return conditions.stream().filter(condition -> condition.grade() == grade)
                .map(condition -> cited(kind, title + condition.asked().text(), condition.sentences()));
    }

    private Stream<PlaceNote.Line> placeType(
            Read place,
            Decided decided
    ) {
        return switch (place.match()) {
            case INSIDE -> Stream.of(place.insideFact() == null
                    ? cited(Kind.CONFIRMED, "이 안에 있어요: " + place.type(), place.typeSentences())
                    : new PlaceNote.Line(Kind.CONFIRMED, "이 안에 있어요: %s “%s”".formatted(place.type(), place.insideFact()), List.of()));
            case SIMILAR -> Stream.of(new PlaceNote.Line(Kind.CAUTION, "비슷한 곳이에요: " + difference(place.type(), decided.askedTypes()), List.of()));
            default -> Stream.empty();
        };
    }

    private static PlaceNote.Line cited(
            Kind kind,
            String text,
            List<Sentence> sentences
    ) {
        String quotes = sentences.stream().map(sentence -> "“%s”".formatted(sentence.text())).collect(Collectors.joining(" "));
        return new PlaceNote.Line(kind, text + " " + quotes, sentences.stream().map(Sentence::citation).toList());
    }

    /** "시장은 아니고 거리예요". */
    private String difference(
            String type,
            List<String> askedTypes
    ) {
        String itself = type + (endsWithConsonant(type) ? "이에요" : "예요");
        String asked = types.each(askedTypes).map(PlaceTypes.Type::name).collect(Collectors.joining("이나 "));
        return asked.isEmpty() ? itself : asked + (endsWithConsonant(asked) ? "은" : "는") + " 아니고 " + itself;
    }

    private static boolean endsWithConsonant(String word) {
        return (word.charAt(word.length() - 1) - FIRST_SYLLABLE) % FINAL_CONSONANTS != 0;
    }
}
