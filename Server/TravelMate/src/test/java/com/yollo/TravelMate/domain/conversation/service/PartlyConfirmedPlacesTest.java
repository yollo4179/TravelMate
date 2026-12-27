package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Citation;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Kind;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Place;
import com.yollo.TravelMate.domain.conversation.service.RecommendationEvidence.Sentence;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Condition;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.JudgedPlace;
import com.yollo.TravelMate.domain.conversation.service.RecommendationJudge.Verdict;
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
    private final PlaceTypes types = new PlaceTypes(new LclsSystemCodeLookup(mapper), mapper);
    private String answer;

    @BeforeEach
    void answersAreGiven() {
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenAnswer(call -> LlmTurn.builder().content(answer).build());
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
        answer = answer("PREFER", conditions.split(",").length, said, excluded);
        assertThat(shown(message, judged(places, conditions), List.of(), List.of())).containsExactlyElementsOf(
                expected == null ? List.of() : List.of(expected.split(" ")));
    }

    @Test
    void placesShownBeforeAndSecondConfirmedPlaceCloseTheSection() {
        answer = answer("PREFER", 1, "PARK", null);
        var judged = judged("가:근린공원:M 나:근린공원:N 다:근린공원:N 라:근린공원:M", "조용함");
        assertThat(shown("조용한 공원", judged, List.of(judged.get(0)), List.of(2L))).containsExactly("라", "다");
        assertThat(shown("조용한 공원", judged, List.of(judged.get(0), judged.get(3)), List.of())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"휠체어로 갈 수 있음", "유모차 끌기 편한 곳", "계단이 거의 없는", "반려동물 동반 가능", "나이 제한 없음", "7세 이하 입장", "실내에서 오래 있을 곳"})
    void whatDecidesWhetherOneCanGoIsAlwaysRequired(String condition) throws Exception {
        assertThat(level(condition, "PREFER", "MOOD")).isEqualTo(ConditionLevels.Level.MUST);
    }

    @ParameterizedTest
    @CsvSource({"MUST, MOOD, PREFER", "MUST, COMPANION, PREFER", "MUST, ACTIVITY, PREFER", "PREFER, ACCESS, MUST", "MUST, OTHER, MUST", "PREFER, OTHER, PREFER"})
    void theKindDecidesBeforeTheModel(
            String answered,
            String kind,
            ConditionLevels.Level expected
    ) throws Exception {
        assertThat(level("조용함", answered, kind)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "모르겠어요",
            "{\"conditions\":[{\"id\":1,\"level\":\"PREFER\",\"kind\":\"MOOD\"}],\"placeTypes\":[\"PARK\"],\"excludedPlaceTypes\":[]}",
            "{\"conditions\":[{\"id\":1,\"level\":\"PREFER\",\"kind\":\"MOOD\"},{\"id\":1,\"level\":\"PREFER\",\"kind\":\"MOOD\"}],\"placeTypes\":[\"PARK\"],\"excludedPlaceTypes\":[]}",
            "{\"conditions\":[{\"id\":1,\"level\":\"PREFER\",\"kind\":\"MOOD\"},{\"id\":2,\"level\":\"PREFER\",\"kind\":\"MOOD\"}],\"placeTypes\":[\"BEACH\"],\"excludedPlaceTypes\":[]}"
    })
    void aBrokenAnswerLeavesTheSectionOut(String broken) {
        answer = broken;
        assertThat(shown("조용하고 넓은 공원", judged("가:근린공원:MN", "조용함,넓음"), List.of(), List.of())).isEmpty();
    }

    @Test
    void aLateAnswerLeavesTheSectionOutAndTheSettingIsOffByDefault() {
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenAnswer(call -> {
            Thread.sleep(3 * TIMEOUT.toMillis());
            return LlmTurn.builder().content(answer("PREFER", 1, "PARK", null)).build();
        });
        var judged = judged("가:근린공원:N", "조용함");
        assertThat(shown("조용한 공원", judged, List.of(), List.of())).isEmpty();

        LlmClient unused = mock(LlmClient.class);
        assertThat(section(unused, false).start("조용한 공원", judged)).isNull();
        verify(unused, never()).chat(anyList(), anyList(), any(StructuredOutput.class));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
            공원 | -              | 이야기하기 좋음 | 공원은 맞는데, 이야기하기 좋은지는 후기에서 확인하지 못했어.
            거리 | 활기찬 곳      | 조용한 곳,산책로 | 거리는 맞고, 활기찬 건 확인했는데, 조용한지, ‘산책로’에 맞는지는 후기에서 확인하지 못했어.
            -    | 볼거리가 많음,그늘이 있음 | 쉴 곳 | 볼거리가 많은 것, 그늘이 있는 건 확인했는데, ‘쉴 곳’에 맞는지는 후기에서 확인하지 못했어.
            산책길 | -            | -               | 산책길은 맞는데, 후기에서는 확인하지 못했어.
            """)
    void theLineTellsWhatIsKnownFromWhatIsNot(
            String type,
            String confirmed,
            String unknown,
            String expected
    ) {
        assertThat(PartlyConfirmedLine.of(type, list(confirmed), list(unknown))).isEqualTo(expected);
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

    private ConditionLevels.Level level(
            String condition,
            String level,
            String kind
    ) throws Exception {
        return ConditionLevels.level(condition, mapper.readTree("{\"level\":\"" + level + "\",\"kind\":\"" + kind + "\"}"));
    }

    private List<String> shown(
            String message,
            List<JudgedPlace> judged,
            List<JudgedPlace> recommended,
            List<Long> hidden
    ) {
        var section = section(llm, true);
        return section.execute(section.start(message, judged), judged, recommended, hidden).stream().map(shown -> shown.place().place().name()).toList();
    }

    private PartlyConfirmedPlaces section(
            LlmClient client,
            boolean enabled
    ) {
        var lili = new LiliTurns(ConversationGenerationPipeline.defaults(client), mapper);
        return new PartlyConfirmedPlaces(new ConditionLevels(lili, types, mapper, TIMEOUT), types, cards, mapper, enabled);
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

    private static String answer(
            String level,
            int conditions,
            String said,
            String excluded
    ) {
        String levels = IntStream.rangeClosed(1, conditions)
                .mapToObj(id -> "{\"id\":%d,\"level\":\"%s\",\"kind\":\"OTHER\"}".formatted(id, level)).collect(Collectors.joining(","));
        return "{\"conditions\":[%s],\"placeTypes\":[%s],\"excludedPlaceTypes\":[%s]}".formatted(levels, quoted(said), quoted(excluded));
    }

    private static String quoted(String id) {
        return id == null ? "" : "\"" + id + "\"";
    }

    private static List<String> list(String values) {
        return values == null ? List.of() : Arrays.asList(values.split(","));
    }
}
