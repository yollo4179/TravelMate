package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.ai.rerank.base.RerankClient;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Citation;
import com.yollo.TravelMate.domain.conversation.data.PlaceNote;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.service.ConditionLevels.Level;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Kind;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Place;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.source.tourapi.classification.LclsSystemCodeLookup;

/** 장소는 "이름:분류:조건별 판정" 꼴로 적는다. 판정은 M 충족, U 불충족, N 근거 없음, C 엇갈림. */
class PartlyConfirmedPlacesTest {
    private static final Map<Character, Verdict> VERDICTS = Map.of(
            'M', Verdict.MET, 'U', Verdict.UNMET, 'N', Verdict.NO_EVIDENCE, 'C', Verdict.CONFLICTING);
    private static final Duration TIMEOUT = Duration.ofMillis(400);
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final PlaceCardRepository cards = mock(PlaceCardRepository.class);
    private final PlaceSemanticSearchClient search = mock(PlaceSemanticSearchClient.class);
    private final PlaceTypes types = new PlaceTypes(new LclsSystemCodeLookup(mapper), mapper);
    private final Set<Long> opposed = new HashSet<>();
    /** 근거와 관계없다고 리랭커가 볼 조건. */
    private final Set<String> unrelated = new HashSet<>();
    private final List<List<Long>> askedPlaces = new ArrayList<>();
    /** LLM은 충족이라 했으나 리랭커를 통과하지 못한 곳으로 남는 자리를 채울지. */
    private boolean fillsWithUncertain;
    // 몸 상태를 말해 다닐 수 있다고 적힌 곳에서만 찾은 질문인가.
    private boolean narrowed;
    private String answer;

    @BeforeEach
    void answersAreGiven() {
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenAnswer(call -> LlmTurn.builder().content(answered(call)).build());
        when(search.placeTexts(any())).thenAnswer(call -> call.<Collection<Long>>getArgument(0).stream()
                .collect(Collectors.toMap(Function.identity(), id -> List.of("설명이다. 후기다.", "후기다."))));
    }

    private String answered(InvocationOnMock call) throws Exception {
        if (!call.<StructuredOutput>getArgument(2).name().equals(LiliTurnContract.OPPOSING_EVIDENCE_NAME)) return answer;
        List<LlmMessage> messages = call.getArgument(0);
        var places = mapper.readTree(messages.get(messages.size() - 1).content()).path("places");
        assertThat(places).allSatisfy(place -> assertThat(place.path("sentences")).hasSize(2));
        List<Long> ids = StreamSupport.stream(places.spliterator(), false).map(place -> place.path("placeId").asLong()).toList();
        askedPlaces.add(ids);
        return "{\"places\":[%s]}".formatted(ids.stream().map(id -> "{\"placeId\":%d,\"opposes\":[%s]}".formatted(
                id, "{\"condition\":1,\"sentence\":2,\"says\":\"시끄럽다\",\"opposite\":\"%s\"}".formatted(opposed.contains(id) ? "YES" : "NO"))).collect(Collectors.joining(",")));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
            # 질문 | 말한 종류 | 뺀 종류 | 조건 | 장소 | 보일 곳
            조용한 공원           | PARK       | -    | 조용함               | 가:근린공원:N 나:고궁:N 다공원:고궁:N 라:시민공원:U 마:소공원:C | 가 다공원
            조용한 곳             | -          | -    | 조용함               | 가:근린공원:N                             | -
            조용하고 넓은 곳      | -          | -    | 조용함,넓음          | 가:근린공원:NN 나:고궁:MN 다:고궁:NM 라:고궁:MU | 나 다
            조용하고 넓은 데      | PARK       | -    | 조용함,넓음          | 가:근린공원:NN 나:고궁:MN                  | 나
            공원 말고 조용하고 넓은 곳 | -     | PARK | 조용함,넓음          | 가:근린공원:MN 나공원:고궁:MN 다:고궁:MN    | 다
            유모차 되는 조용한 공원 | PARK     | -    | 유모차로 다니기 좋음,조용함 | 가:근린공원:NM 나:근린공원:MN 다:근린공원:NN | 나
            넓고 조용한 공원      | PARK       | -    | 조용함,넓음          | 가:근린공원:NN 나:근린공원:NN 다:근린공원:MN | 다 가
            전시 볼 곳            | EXHIBITION | -    | 조용함               | 가:전시관:N 나미술관:건물:N 다:도서관:N     | 가 나미술관
            """)
    void onlyPlacesThatPassEveryRuleAreShown(
            String message,
            String said,
            String excluded,
            String conditions,
            String places,
            String expected
    ) {
        answer = answer("PREFER", conditions, said, excluded);
        assertThat(shown(message, judged(places, conditions), List.of(), List.of())).containsExactlyElementsOf(
                expected == null ? List.of() : List.of(expected.split(" ")));
    }

    /** 리랭커를 통과하지 못하는 조건은 문구에 "?"를 붙인다. 필수 조건은 "!"를 붙인다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
            # 질문 | 말한 종류 | 조건 | 장소 | 끌 때 | 켤 때
            느긋한? 곳           | -    | 느긋한?         | 가:고궁:M 나:고궁:N 다:고궁:U 라:고궁:C      | -   | 가
            느긋한? 곳           | -    | 느긋한?         | 가:고궁:M 나:고궁:M 다:고궁:M                | -   | 가 나
            느긋한? 넓은 곳      | -    | 느긋한?,넓은    | 가:고궁:MU 나:고궁:MN 다:고궁:MM 라:고궁:NM  | 다 라 | 다 라
            느긋한? 한가한? 곳   | -    | 느긋한?,한가한? | 가:고궁:MN 나:고궁:MM                        | -   | 나
            느긋한? 안전한!? 곳  | -    | 느긋한?,안전한!? | 가:고궁:MM                                  | -   | -
            느긋한? 안전한! 곳   | -    | 느긋한?,안전한! | 가:고궁:MM                                   | -   | 가
            느긋한? 유모차? 곳   | -    | 느긋한?,유모차? | 가:고궁:MM                                   | -   | -
            느긋한? 공원         | PARK | 느긋한?         | 가:고궁:M 나:근린공원:N                      | 나  | 나
            """)
    void leftSeatsAreFilledWithPlacesThatOnlyTheRerankerDoubts(
            String message,
            String said,
            String conditions,
            String places,
            String without,
            String with
    ) {
        List<String> texts = list(conditions);
        unrelated.addAll(texts.stream().filter(text -> text.endsWith("?")).toList());
        answer = levels(quoted(said), IntStream.range(0, texts.size()).mapToObj(index -> condition(index + 1, "WANTED",
                part(texts.get(index), texts.get(index), texts.get(index).contains("!") ? "MUST" : "PREFER"))).toArray(String[]::new));
        assertThat(shown(message, judged(places, conditions), List.of(), List.of())).containsExactlyElementsOf(names(without));
        fillsWithUncertain = true;
        assertThat(shown(message, judged(places, conditions), List.of(), List.of())).containsExactlyElementsOf(names(with));
    }

    @Test
    void placesTheRerankerDoubtsComeAfterTheOthersAndOnlyWhenNothingIsConfirmed() {
        fillsWithUncertain = true;
        unrelated.addAll(List.of("느긋한", "한가한"));
        answer = answer("PREFER", "느긋한,한가한,넓은", null, null);
        var judged = judged("가:고궁:MMM 나:고궁:NNM 다:고궁:MMM", "느긋한,한가한,넓은");
        assertThat(shown("느긋한 한가한 넓은 곳", judged, List.of(), List.of())).containsExactly("가", "나");

        unrelated.add("넓은");
        assertThat(shown("느긋한 한가한 넓은 곳", judged, List.of(), List.of())).containsExactly("가", "다");
        assertThat(shown("느긋한 한가한 넓은 곳", judged, List.of(judged.get(1)), List.of())).isEmpty();
        opposed.add(1L);
        assertThat(shown("느긋한 한가한 넓은 곳", judged, List.of(), List.of())).containsExactly("다");
        narrowed = true;
        assertThat(shown("느긋한 한가한 넓은 곳", judged, List.of(), List.of())).as("몸 상태를 말한 질문").isEmpty();
    }

    @Test
    void aWholeConditionTheRerankerDoubtsStaysUncertainEvenWhenItsPartsPass() {
        fillsWithUncertain = true;
        String whole = "휴대용 의자 펴고 쉬기";
        unrelated.add(whole);
        answer = levels("", condition(1, "WANTED", part(whole, "의자 펴기", "PREFER")));
        var shown = places(whole, judged("가:고궁:M", whole));
        assertThat(shown).singleElement().satisfies(place -> assertThat(place.note().lines()).extracting(PlaceNote.Line::text)
                .containsExactly("확실하지 않음: 의자 펴기 이름표", "후기에 이렇게 나와 있어: “글”"));

        answer = levels("", condition(1, "WANTED", part(whole, "의자 펴기", "MUST")));
        assertThat(places(whole, judged("가:고궁:M", whole))).isEmpty();
    }

    @Test
    void onlyTheSentenceClosestToAnUncertainConditionIsQuoted() {
        fillsWithUncertain = true;
        unrelated.add("느긋한");
        answer = answer("PREFER", "느긋한", null, null);
        judged("가:고궁:M", "느긋한");
        var far = new Sentence(1, Kind.VISITOR_REVIEW, new Citation(1L, "e", "s", "먼 글"));
        var close = new Sentence(2, Kind.PLACE_DESCRIPTION, new Citation(1L, "e", "s", "가까운 글"));
        var place = new JudgedPlace(new Place(1L, "가", List.of(far, close)), List.of(new Condition("느긋한", Verdict.MET, List.of(far, close), List.of())), List.of());
        assertThat(places("느긋한 곳", List.of(place))).singleElement().satisfies(shown -> assertThat(shown.note().lines())
                .extracting(line -> line.kind() + " " + line.text())
                .containsExactly("UNCERTAIN 확실하지 않음: 느긋한 이름표", "UNCERTAIN 소개 글에 이렇게 나와 있어: “가까운 글”"));
    }

    @Test
    void placesShownBeforeAndSecondConfirmedPlaceCloseTheSection() {
        answer = answer("PREFER", "조용함", "PARK", null);
        var judged = judged("가:근린공원:M 나:근린공원:N 다:근린공원:N 라:근린공원:M", "조용함");
        assertThat(shown("조용한 공원", judged, List.of(judged.get(0)), List.of(2L))).containsExactly("라", "다");
        assertThat(shown("조용한 공원", judged, List.of(judged.get(0), judged.get(3)), List.of())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"휠체어로 갈 수 있음", "유모차 끌기 편한 곳", "계단이 거의 없는", "반려동물 동반 가능", "나이 제한 없음", "7세 이하 입장", "실내에서 오래 있을 곳"})
    void whatDecidesWhetherOneCanGoIsAlwaysRequired(String condition) throws Exception {
        assertThat(parts(condition, condition, part(condition, condition, "PREFER"))).extracting(ConditionLevels.Part::level).containsExactly(Level.MUST);
        // 나누면서 그 말이 사라졌으면 남은 부분을 모두 필수로 본다.
        assertThat(parts(condition + " 산책", condition, part("산책", "산책하기", "PREFER"))).extracting(ConditionLevels.Part::level).containsExactly(Level.MUST);
    }

    @ParameterizedTest
    @CsvSource({"MUST, MUST", "PREFER, PREFER"})
    void otherConditionsFollowTheAnswer(
            String answered,
            Level expected
    ) throws Exception {
        assertThat(parts("허리가 아파서", "허리가 아파서", part("허리가 아파서", "오래 걷지 않음", answered))).extracting(ConditionLevels.Part::level).containsExactly(expected);
    }

    @Test
    void eachPartOfOneConditionIsCheckedOnItsOwn() {
        String bundled = "간식 먹으면서 보드게임 하기 좋은";
        answer = levels("", condition(1, "WANTED", part("간식 먹으면서", "간식 먹기", "PREFER"), part("보드게임 하기 좋은", "보드게임 하기", "PREFER")));
        unrelated.add("보드게임 하기");
        var judged = judged("가:근린공원:M 나:고궁:N", bundled);
        assertThat(places(bundled + " 곳", judged)).extracting(shown -> shown.note().lines().stream().map(PlaceNote.Line::text).limit(2).toList())
                .containsExactly(List.of("확인: 간식 먹기 이름표", "못 찾음: 보드게임 하기 이름표"));

        answer = levels("", condition(1, "WANTED", part("간식 먹으면서", "간식 먹기", "PREFER"), part("보드게임 하기 좋은", "보드게임 하기", "MUST")));
        assertThat(places(bundled + " 곳", judged)).isEmpty();
    }

    /** 88개 시험의 G2 대현문화공원. 두 조건에서 "바람 쐬기"가 나와 하나만 확인됐다. */
    @Test
    void aLabelThatWasAlsoNotFoundIsShownOnlyAsNotFound() {
        String breeze = part("바람 쐬기 좋은", "바람 쐬기 좋은 곳", "바람 쐬기", "PREFER");
        answer = levels("", condition(1, "WANTED", part("조용하고", "조용한 곳", "조용한 곳", "PREFER"), breeze), condition(2, "WANTED", breeze));
        assertThat(labels("조용하고 바람 쐬기 좋은 데 없을까?", judged("서울역옥상정원:주제공원:MM 대현문화공원:도시공원:MN", "조용한,바람 쐬기 좋은")))
                .containsExactly(List.of("확인: 조용한 곳, 바람 쐬기"), List.of("확인: 조용한 곳", "못 찾음: 바람 쐬기"));
    }

    /** 말한 조건은 셋이고 앞의 둘은 이름표가 같다. 뜻만 비슷한 이름표는 합치지 않는다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
            # 첫 이름표 | 둘째 이름표 | 첫 조건의 단계 | 장소 | 보일 곳과 이름표
            바람 쐬기   | 바람쐬기!   | PREFER | 가:고궁:MNM         | 확인: 넓음/못 찾음: 바람 쐬기
            바람 쐬기   | 바람쐬기    | PREFER | 가:고궁:MNN 나:고궁:NNM | 확인: 넓음/못 찾음: 바람 쐬기
            바람 쐬기   | 바람쐬기    | MUST   | 가:고궁:MNM 나:고궁:MMN | 확인: 바람 쐬기/못 찾음: 넓음
            바람 쐬기   | 바람쐬기    | PREFER | 가:고궁:MMN         | 확인: 바람 쐬기/못 찾음: 넓음
            바람 쐬기   | 바람 맞기   | PREFER | 가:고궁:MNM         | 확인: 바람 쐬기, 넓음/못 찾음: 바람 맞기
            """)
    void sameLabelsAreMergedAndAPlaceLeftWithoutAConfirmedOneIsReplaced(
            String first,
            String second,
            String level,
            String places,
            String expected
    ) {
        answer = levels("",
                condition(1, "WANTED", part("시원한", "시원한 바람", first, level)),
                condition(2, "WANTED", part("상쾌한", "상쾌한 바람", second, "PREFER")),
                condition(3, "WANTED", part("넓은", "넓은 곳", "넓음", "PREFER")));
        assertThat(labels("시원한 상쾌한 넓은 곳", judged(places, "시원한,상쾌한,넓은"))).containsExactly(List.of(expected.split("/")));
    }

    @Test
    void aPlaceTypeThatWasAlsoNotFoundIsNotConfirmed() {
        answer = levels(quoted("PARK"), condition(1, "WANTED", part("공원 같은", "공원 같은 분위기", "공원", "PREFER")));
        assertThat(labels("공원 같은 공원", judged("가:근린공원:N 나:근린공원:M", "공원 같은"))).containsExactly(List.of("확인: 공원"));
    }

    @Test
    void whatTheUserOnlyAllowedIsNotACondition() {
        answer = levels("", condition(1, "ALLOWED"), condition(2, "WANTED", part("넓은", "넓음", "PREFER")), condition(3, "WANTED", part("조용한", "조용함", "PREFER")));
        var judged = judged("가:근린공원:UMN", "멀어도 됨,넓음,조용함");
        assertThat(shown("멀어도 되니 넓은 데 조용한 곳", judged, List.of(), List.of())).containsExactly("가");
        assertThat(judged.get(0).conditions()).hasSize(3);
    }

    @Test
    void aPlaceWithOpposingEvidenceIsReplacedByTheNextOne() {
        answer = answer("PREFER", "조용함", "PARK", null);
        opposed.addAll(List.of(1L, 3L));
        var judged = judged("가:근린공원:N 나:근린공원:N 다:근린공원:N 라:근린공원:N 마:근린공원:N", "조용함");
        assertThat(shown("조용한 공원", judged, List.of(), List.of())).containsExactly("나", "라");
        assertThat(askedPlaces).containsExactly(List.of(1L, 2L), List.of(3L), List.of(4L));

        doThrow(new IllegalStateException()).when(search).placeTexts(any());
        assertThat(shown("조용한 공원", judged, List.of(), List.of())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "모르겠어요",
            // 조건 하나를 빠뜨림
            "{\"conditions\":[{\"id\":1,\"role\":\"PLACE_TYPE\",\"parts\":[]}],\"missedMusts\":[],\"placeTypes\":[\"PARK\"],\"excludedPlaceTypes\":[]}",
            // 바란 조건을 비워 둠
            "{\"conditions\":[{\"id\":1,\"role\":\"WANTED\",\"parts\":[]},{\"id\":2,\"role\":\"PLACE_TYPE\",\"parts\":[]}],\"missedMusts\":[],\"placeTypes\":[\"PARK\"],\"excludedPlaceTypes\":[]}",
            // 질문에 없는 말에서 나온 부분
            "{\"conditions\":[{\"id\":1,\"role\":\"WANTED\",\"parts\":[{\"said\":\"그늘진\",\"basis\":\"WISH\",\"text\":\"그늘\",\"label\":\"그늘\",\"ifNotMet\":\"아쉽다\",\"level\":\"PREFER\"}]},{\"id\":2,\"role\":\"PLACE_TYPE\",\"parts\":[]}],\"missedMusts\":[],\"placeTypes\":[\"PARK\"],\"excludedPlaceTypes\":[]}"
    })
    void aBrokenAnswerLeavesTheSectionOut(String broken) {
        answer = broken;
        assertThat(shown("조용하고 넓은 공원", judged("가:근린공원:MN", "조용함,넓음"), List.of(), List.of())).isEmpty();
    }

    @Test
    void aRequiredConditionNobodyCheckedLeavesTheSectionOut() {
        answer = answer("PREFER", "조용함", "PARK", null).replace("\"missedMusts\":[]", "\"missedMusts\":[{\"said\":\"조용한\",\"text\":\"오래 걷지 않음\"}]");
        assertThat(shown("조용한 공원", judged("가:근린공원:N", "조용함"), List.of(), List.of())).isEmpty();
    }

    @Test
    void aLateAnswerLeavesTheSectionOutAndNothingIsAskedWhenItIsTurnedOff() {
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenAnswer(call -> {
            Thread.sleep(3 * TIMEOUT.toMillis());
            return LlmTurn.builder().content(answer("PREFER", "조용함", "PARK", null)).build();
        });
        var judged = judged("가:근린공원:N", "조용함");
        assertThat(shown("조용한 공원", judged, List.of(), List.of())).isEmpty();

        LlmClient unused = mock(LlmClient.class);
        assertThat(section(unused, false).start("조용한 공원", judged)).isEmpty();
        verify(unused, never()).chat(anyList(), anyList(), any(StructuredOutput.class));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "CONVERSATION_UNCERTAIN_PLACES, partly-confirmed.uncertain.enabled, true",
            "CONVERSATION_BODY_CONDITION, body-condition.enabled, true",
            "CONVERSATION_BODY_GUIDE, body-guide.enabled, false"
    })
    void eachFeatureFollowsItsDefaultUnlessTheSettingFlipsIt(
            String setting,
            String property,
            boolean byDefault
    ) {
        Stream.of(byDefault, !byDefault).forEach(enabled -> new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues(enabled == byDefault ? new String[0] : new String[]{setting + "=" + enabled})
                .run(context -> assertThat(context.getEnvironment().getProperty("travelmate.conversation." + property, Boolean.class)).isEqualTo(enabled)));
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"-, true", "false, false"})
    void theSectionIsOnUnlessTheSettingTurnsItOff(
            String setting,
            boolean enabled
    ) {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues(setting == null ? new String[0] : new String[]{"CONVERSATION_PARTLY_CONFIRMED=" + setting})
                .run(context -> assertThat(context.getEnvironment().getProperty("travelmate.conversation.partly-confirmed.enabled", Boolean.class))
                        .isEqualTo(enabled));
    }

    @Test
    void everyTypeCanBeFoundByItsCodeOrNameAndEveryCodeExists() {
        var codes = new LclsSystemCodeLookup(mapper);
        assertThat(codes.namesUnder("VE03")).contains("도시공원", "근린공원", "시민공원");
        assertThat(types.words()).allSatisfy((id, words) -> assertThat(words).isNotEmpty());
        assertThat(types.confirmed(List.of("MUSEUM"), "시험관(종로)", "박물관")).isPresent();
        assertThat(types.confirmed(List.of("CATHEDRAL"), "시험성당(중구)", "기독교")).isPresent();
        assertThat(types.confirmed(List.of("CATHEDRAL"), "시험교회", "기독교")).isEmpty();
        assertThat(types.spoken(List.of("PARK", "CAFE"), "커피 마시기 좋은 공원")).containsExactly("PARK");
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "RIVER, 거북선나루터(이촌 수상훈련장), 강, false",
            "OBSERVATORY, 한강플플, 타워 / 전망대, false",
            "MUSEUM, 크라운해태 키즈뮤지엄, 화장품/주류/먹거리, false",
            "EXHIBITION, 템플스테이 홍보관, 전시관, false",
            "THEME_PARK, 키즈런스포츠파크 노원점, 테마파크, false",
            "PALACE, 황학정, 고궁, false",
            "HERITAGE, 황학정, 고궁, true",
            "ZOO, 헬로애니멀, 동물원, true",
            "FOREST, 오동근린공원 유아숲체험장, 숲, true",
            "THEME_PARK, 노원 점프, 테마파크, true"
    })
    void placesWhoseCategoryIsWrongFollowTheCorrection(
            String asked,
            String name,
            String category,
            boolean confirmed
    ) {
        assertThat(types.confirmed(List.of(asked), name, category).isPresent()).isEqualTo(confirmed);
    }

    private List<ConditionLevels.Part> parts(
            String message,
            String condition,
            String part
    ) throws Exception {
        return ConditionLevels.parts(message, condition, mapper.readTree(condition(1, "WANTED", part)), false);
    }

    private List<String> shown(
            String message,
            List<JudgedPlace> judged,
            List<JudgedPlace> recommended,
            List<Long> hidden
    ) {
        return places(message, judged, recommended, hidden).stream().map(shown -> shown.place().place().name()).toList();
    }

    private List<List<String>> labels(
            String message,
            List<JudgedPlace> judged
    ) {
        return places(message, judged).stream().map(shown -> shown.note().lines().stream()
                .filter(line -> line.kind() != PlaceNote.Kind.REASON).map(PlaceNote.Line::text).toList()).toList();
    }

    private List<PartlyConfirmedPlaces.Shown> places(
            String message,
            List<JudgedPlace> judged
    ) {
        return places(message, judged, List.of(), List.of());
    }

    private List<PartlyConfirmedPlaces.Shown> places(
            String message,
            List<JudgedPlace> judged,
            List<JudgedPlace> recommended,
            List<Long> hidden
    ) {
        var section = section(llm, true);
        var checked = new RerankerSupportCheck(new RelatedUnlessListed(), 0.01).execute(judged);
        return section.shown(section.execute(section.start(message, judged), judged, checked, recommended, hidden, Map.of(), !narrowed));
    }

    private PartlyConfirmedPlaces section(
            LlmClient client,
            boolean enabled
    ) {
        var lili = new LiliTurns(ConversationGenerationPipeline.defaults(client), mapper);
        return new PartlyConfirmedPlaces(
                new ConditionLevels(lili, types, mapper),
                new RerankerSupportCheck(new RelatedUnlessListed(), 0.01),
                new OpposingEvidence(lili, search, mapper),
                types,
                cards,
                mapper,
                enabled,
                fillsWithUncertain,
                TIMEOUT
        );
    }

    private final class RelatedUnlessListed implements RerankClient {
        @Override
        public <T> List<Scored<T>> rerank(
                String query,
                List<T> candidates,
                Function<T, String> textOf
        ) {
            return candidates.stream().map(candidate -> new Scored<>(candidate, (unrelated.contains(query) ? 0.001f : 0.5f)
                    + (textOf.apply(candidate).startsWith("가까운") ? 0.001f : 0))).toList();
        }
    }

    private List<JudgedPlace> judged(
            String places,
            String conditions
    ) {
        String[] rows = places.split(" ");
        when(cards.findByIds(any())).thenReturn(IntStream.range(0, rows.length)
                .mapToObj(index -> new PlaceCard(index + 1L, rows[index].split(":")[1], null, null, null))
                .collect(Collectors.toMap(PlaceCard::placeId, card -> card)));
        List<String> texts = list(conditions);
        return IntStream.range(0, rows.length).mapToObj(index -> {
            String[] fields = rows[index].split(":");
            var sentence = new Sentence(index + 1, Kind.VISITOR_REVIEW, new Citation(index + 1L, "e", "s", "글"));
            return new JudgedPlace(new Place(index + 1L, fields[0], List.of(sentence)), IntStream.range(0, texts.size())
                    .mapToObj(number -> new Condition(texts.get(number), VERDICTS.get(fields[2].charAt(number)), List.of(sentence), List.of(sentence)))
                    .toList(), List.of());
        }).toList();
    }

    /** 조건마다 부분 하나. 옮긴 말은 뽑은 조건의 문구 그대로다. */
    private static String answer(
            String level,
            String conditions,
            String said,
            String excluded
    ) {
        List<String> texts = list(conditions);
        return levels(quoted(said), IntStream.range(0, texts.size())
                .mapToObj(index -> condition(index + 1, "WANTED", part(texts.get(index), texts.get(index), level))).toArray(String[]::new))
                .replace("\"excludedPlaceTypes\":[]", "\"excludedPlaceTypes\":[" + quoted(excluded) + "]");
    }

    private static String levels(
            String placeTypes,
            String... conditions
    ) {
        return "{\"conditions\":[%s],\"missedMusts\":[],\"placeTypes\":[%s],\"excludedPlaceTypes\":[]}".formatted(String.join(",", conditions), placeTypes);
    }

    private static String condition(
            int id,
            String role,
            String... parts
    ) {
        return "{\"id\":%d,\"role\":\"%s\",\"parts\":[%s]}".formatted(id, role, String.join(",", parts));
    }

    private static String part(
            String said,
            String text,
            String level
    ) {
        return part(said, text, text + " 이름표", level);
    }

    private static String part(
            String said,
            String text,
            String label,
            String level
    ) {
        return "{\"said\":\"%s\",\"basis\":\"WISH\",\"text\":\"%s\",\"label\":\"%s\",\"ifNotMet\":\"아쉽다\",\"level\":\"%s\"}".formatted(said, text, label, level);
    }

    private static String quoted(String id) {
        return id == null ? "" : "\"" + id + "\"";
    }

    private static List<String> names(String places) {
        return places == null ? List.of() : List.of(places.split(" "));
    }

    private static List<String> list(String values) {
        return values == null ? List.of() : Arrays.asList(values.split(","));
    }
}
