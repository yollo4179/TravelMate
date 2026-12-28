package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.service.ConditionRoles.Role;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.source.tourapi.classification.LclsSystemCodeLookup;

/** 이름표를 붙이는 규칙과, 그 이름표로 추천할 곳을 고르는 규칙. LLM의 답은 정해 준다. */
class ConditionRolesTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final PlaceTypes types = new PlaceTypes(new LclsSystemCodeLookup(mapper), mapper, DecisionMethod.STAGED);
    private final ConditionRoles roles = new ConditionRoles(new LiliTurns(ConversationGenerationPipeline.defaults(llm), mapper), types, mapper);
    private String anyOf = "";
    private String placeTypes = "";

    /** LLM이 수식어라고 답해도 못 가게 되는 조건은 근거가 있어야 한다. */
    @ParameterizedTest
    @CsvSource({
            "휠체어로 갈 수 있음, BLOCKER", "계단이 적음, BLOCKER", "강아지 동반, BLOCKER", "실내임, BLOCKER", "무료임, BLOCKER",
            "밤에도 문을 엶, BLOCKER", "월요일에도 운영, BLOCKER", "아이와 가기 좋음, BLOCKER", "안전함, BLOCKER", "30분이면 다 봄, BLOCKER",
            "주차 가능, BLOCKER", "아기자기함, MODIFIER", "산책하기 좋음, MODIFIER", "아이스크림처럼 예쁨, MODIFIER", "돈의문이 보임, MODIFIER"
    })
    void whatMakesAVisitImpossibleAlwaysNeedsProof(
            String condition,
            Role expected
    ) {
        answers(Role.MODIFIER, Role.PURPOSE);
        assertThat(roles.execute("꽃도 보고 싶어", List.of(condition, "꽃 보기")).byCondition()).containsEntry(condition, expected);
    }

    @Test
    void theOnlyWishBesidesTheTypeIsThePurpose() {
        placeTypes = "\"PARK\"";
        answers(Role.PLACE_TYPE, Role.MODIFIER);
        assertThat(roles.execute("고요한 공원", List.of("공원", "고요함")).byCondition()).containsExactlyInAnyOrderEntriesOf(
                Map.of("공원", Role.PLACE_TYPE, "고요함", Role.PURPOSE));
        placeTypes = "";
        answers(Role.PLACE_TYPE, Role.PURPOSE);
        assertThat(roles.execute("꽃이 있는 데크", List.of("데크", "꽃 보기")).byCondition()).as("표에 없는 종류는 근거를 찾는다").containsEntry("데크", Role.PURPOSE);
    }

    @Test
    void aBlockerLeftOutOfTheConditionsStopsTheRule() {
        assertThatThrownBy(() -> roles.execute("강아지랑 꽃 보면서 걸을 곳", List.of("꽃 보기", "걷기 좋음"))).hasMessageContaining("PET");
    }

    /** 앞은 핵심 목적, 뒤는 다른 이름표. "나"로 말하지 않았거나 이름표가 다르면 둘 다 확인돼야 한다. */
    @ParameterizedTest
    @CsvSource({
            "그림이나 조각을 볼 수 있는 곳, PURPOSE, 조각 보기, true",
            "그림하고 조각을 볼 수 있는 곳, PURPOSE, 조각 보기, false",
            "그림이나 실내에서 쉴 곳, PURPOSE, 실내, false"
    })
    void oneOfTwoIsEnoughOnlyWhenTheUserSaidOrAndBothAreTheSameKind(
            String message,
            Role second,
            String condition,
            boolean enough
    ) {
        anyOf = "{\"ids\":[1,2]}";
        answers(Role.PURPOSE, second);
        List<String> conditions = List.of("그림 보기", condition);
        assertThat(passed(message, place(1, conditions, Verdict.MET, Verdict.NO_EVIDENCE))).hasSize(enough ? 1 : 0);
    }

    @Test
    void theSpokenTypeMustBeConfirmedByNameOrCategory() {
        placeTypes = "\"PARK\"";
        answers(Role.PURPOSE, Role.MODIFIER);
        List<String> conditions = List.of("꽃 보기", "걷기 좋음");
        assertThat(passed("꽃 보면서 걸을 공원", place(1, conditions, Verdict.MET, Verdict.NO_EVIDENCE))).isEmpty();
        assertThat(passed("꽃 보면서 걸을 공원", new JudgedPlace(new RecommendationEvidence.Place(1, "꽃공원", List.of()),
                conditions(conditions, Verdict.MET, Verdict.NO_EVIDENCE), List.of()))).singleElement()
                .satisfies(passed -> assertThat(passed.unchecked()).containsExactly("둘째 말인지는 확인하지 못했어"));
    }

    @Test
    void withoutAPurposeNothingIsSkipped() {
        answers(Role.MODIFIER, Role.MODIFIER);
        assertThat(passed("아늑하고 예쁜 곳", place(1, List.of("아늑함", "예쁨"), Verdict.MET, Verdict.NO_EVIDENCE))).isEmpty();
    }

    @Test
    void aNameEndingInGilIsAStreetUnlessItIsATrail() {
        assertThat(types.confirmed(List.of("STREET"), "신사동 가로수길", "기타체험관광")).isPresent();
        assertThat(types.confirmed(List.of("STREET"), "이태원 관광특구", "관광단지")).isPresent();
        assertThat(types.confirmed(List.of("STREET"), "종로 청계 관광특구", "관광단지")).isEmpty();
        assertThat(types.confirmed(List.of("STREET"), "하늘공원 메타세쿼이아 숲길", "둘레길")).isEmpty();
        assertThat(types.confirmed(List.of("TRAIL"), "하늘공원 메타세쿼이아 숲길", null)).isPresent();
    }

    private List<SkippedModifiers.Passed> passed(
            String message,
            JudgedPlace place
    ) {
        var cards = mock(PlaceCardRepository.class);
        when(cards.findByIds(any())).thenAnswer(call -> call.<List<Long>>getArgument(0).stream()
                .collect(Collectors.toMap(Function.identity(), id -> new PlaceCard(id, "박물관", null, null, null))));
        return new SkippedModifiers(roles, types, cards, new RetriedCalls(Duration.ofSeconds(5)), mapper, true)
                .execute(message, List.of(place), List.of(), 3);
    }

    private static JudgedPlace place(
            long id,
            List<String> conditions,
            Verdict... verdicts
    ) {
        return new JudgedPlace(new RecommendationEvidence.Place(id, "장소" + id, List.of()), conditions(conditions, verdicts), List.of());
    }

    private static List<Condition> conditions(
            List<String> texts,
            Verdict... verdicts
    ) {
        return IntStream.range(0, verdicts.length).mapToObj(index -> new Condition(texts.get(index), verdicts[index], List.of(), List.of())).toList();
    }

    private void answers(Role... given) {
        List<String> labels = List.of("첫째 말인지", "둘째 말인지");
        String conditions = IntStream.range(0, given.length).mapToObj(index -> """
                {"id":%d,"ifNotMet":"아쉽다","role":"%s","label":"%s"}""".formatted(index + 1, given[index], labels.get(index))).collect(Collectors.joining(","));
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenReturn(LlmTurn.builder().content("""
                {"conditions":[%s],"anyOf":[%s],"missedBlockers":[],"placeTypes":[%s],"excludedPlaceTypes":[]}"""
                .formatted(conditions, anyOf, placeTypes)).build());
    }
}
