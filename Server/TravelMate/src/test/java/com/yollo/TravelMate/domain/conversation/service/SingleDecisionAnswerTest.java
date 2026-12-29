package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousUse;
import com.yollo.TravelMate.domain.plan.prompts.ContextPlanPromptFactory.CitationSource;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.data.internal.PlaceContainment;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.repository.PlaceContainmentRepository;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;
import com.yollo.TravelMate.domain.place.source.tourapi.classification.LclsSystemCodeLookup;

/** 장소 n의 문장은 하나고 번호도 n이다. 이름은 "가1", "나2"처럼 끝에 번호를 붙이고 종류는 분류로 정한다. */
class SingleDecisionAnswerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final PlaceCardRepository cards = mock(PlaceCardRepository.class);
    private final PlaceContainmentRepository containments = mock(PlaceContainmentRepository.class);
    private DecisionMethod method = DecisionMethod.SINGLE_CALL;
    private boolean walkableOnly;
    private List<String> similarTypes = List.of();

    /** 등급: 장소 번호:조건 번호와 등급(D 직접, W 약함, A 반대). 문장 번호는 장소 번호와 같다. i는 물은 종류가 안에 있다고 LLM이 고른 문장, t는 포함 관계 표에 있음. 예) 1:2D */
    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
            # 질문 | 조건과 역할 | 말한 종류 | 뺀 종류 | 장소 분류(검색 순위대로) | LLM의 답 | 보일 곳
            # 수식어뿐이면 핵심으로 보고 평균을 낸다: 100+0, 100+100, 40+0
            조용하고 넓은 곳 | 조용함 MODIFIER,넓음 MODIFIER | - | - | 고궁,고궁,고궁,고궁 | 1:1D 2:1D2D 3:1W 4 | 2 1 3
            # 핵심이 있으면 수식어는 점수만 바꾼다
            배 타기 좋은 조용한 곳 | 배 타기 CORE,조용함 MODIFIER | - | - | 고궁,고궁,고궁,고궁 | 1:1D2A 2:1D 3:1D2W 4:2D | 3 2 1
            # 꼭 필요한 조건이 확인된 곳이 점수보다 먼저고, 일부만 확인된 것은 세지 않는다
            배를 무료로 타는 곳 | 배 타기 CORE,무료 REQUIRED | - | - | 고궁,고궁,고궁 | 1:1D2W 2:1W2D 3:1D | 2 1 3
            # 핵심과 꼭 필요한 조건은 반대면 빠진다
            배를 무료로 타는 곳 | 배 타기 CORE,무료 REQUIRED | - | - | 고궁,고궁,고궁 | 1:1D2A 2:1A2D 3:1W | 3
            # 꼭 필요한 조건은 핵심으로 옮기지 않고, 하나라도 확인된 곳만 보인다
            예약 없는 실내 | 예약 없음 REQUIRED,실내 REQUIRED | - | - | 고궁,고궁,고궁,고궁 | 1 2:1W 3:1D2A 4:2D | 4 2
            # 핵심이 없고 꼭 필요한 조건이 있으면 수식어를 올리지 않는다. 수식어만 확인된 곳(2)과 수식어가 반대인 곳(3)은 빠진다
            조용한 무료 공원 | 공원 PLACE_TYPE,조용함 MODIFIER,무료 REQUIRED | PARK | - | 근린공원,근린공원,근린공원,근린공원 | 1:3D 2:2D 3:2A3D 4:2D3W | 1 4
            # 종류: 그 자체, 안에 있음, 안에 있으면 안 되는 종류
            조용한 공원 | 공원 PLACE_TYPE,조용함 MODIFIER | PARK | - | 근린공원,고궁,근린공원 | 1 2:i2D 3:2D | 3
            공원 추천 | 공원 PLACE_TYPE | PARK | - | 근린공원,고궁,근린공원 | 1 2 3 | 1 3
            # 표에 있는 종류가 안에 있는지는 포함 관계 표만 믿는다
            호수 추천 | 호수 PLACE_TYPE | LAKE | - | 고궁,호수,고궁 | 1:t 2 3:i | 2 1
            공원 말고 조용한 곳 | 조용함 MODIFIER | - | PARK | 근린공원,고궁 | 1:1D 2:1D | 2
            # 표에 없는 종류는 그렇다고 말한 문장이 있어야 하고 약함은 받지 않는다
            캠핑장 추천 | 캠핑장 PLACE_TYPE | - | - | 고궁,고궁,고궁,고궁 | 1 2:1W 3:i 4:1D | 4 3
            아무 데나 | 둘러볼 거리가 있음 CORE | - | - | 고궁,고궁 | 1 2:1D | 2
            # 두 번 답한 곳, 답하지 않은 곳, 한 조건에 등급이 둘인 곳은 쓰지 않는다
            공원 추천 | 공원 PLACE_TYPE | PARK | - | 근린공원,근린공원,근린공원 | 1 1 3 | 3
            조용한 곳 | 조용함 MODIFIER | - | - | 고궁,고궁 | 1:1D1A 2:1D 9:1D | 2
            """)
    void theServerScoresTheGradesAndDecidesWhatToShow(
            String message,
            String conditions,
            String types,
            String excluded,
            String categories,
            String places,
            String expected
    ) {
        var response = run(message, categories, answer(conditions, types, excluded, places));
        assertThat(response.items()).extracting(card -> card.path("placeId").asText()).containsExactly(expected.split(" "));
        assertThat(response.nextSearches()).isEmpty();
        verify(llm, times(1)).chat(anyList(), anyList(), any(StructuredOutput.class));
    }

    /** 못 가게 될 수 있는 것이 맨 앞이고, 일부만 확인된 것은 확인했다고 하지 않는다. */
    @Test
    void theCardTellsHowFarEachConditionWasConfirmed() {
        var response = run("배 타는 공원", "근린공원", answer(
                "공원 PLACE_TYPE,배 타기 CORE,무료 REQUIRED,실내 REQUIRED,조용함 MODIFIER", "PARK", null, "1:2D3W5A"));
        assertThat(lines(response)).containsExactly(
                "UNVERIFIED 꼭 확인하세요. 확인하지 못했어요: 실내",
                "UNCERTAIN 일부만 확인됨: 무료 “장소1 글이다.”",
                "CONFIRMED 확인했어요: 공원, 배 타기",
                "REASON 소개 글에 이렇게 나와 있어: “장소1 글이다.”",
                "CAUTION 그렇지 않다는 말이 있어요: 조용함 “장소1 글이다.”");
        assertThat(response.dialogue()).extracting(cut -> cut.text()).containsExactly("1곳 골라 봤어. 확인하지 못한 점은 카드에 적어 뒀어.");
    }

    @Test
    void aModifierNextToARequiredConditionIsShownAsNotConfirmed() {
        assertThat(lines(run("조용한 무료 공원", "근린공원", answer("공원 PLACE_TYPE,조용함 MODIFIER,무료 REQUIRED", "PARK", null, "1:3D"))))
                .contains("CONFIRMED 확인했어요: 공원, 무료", "UNVERIFIED 확인하지 못했어요: 조용함");
    }

    @Test
    void theCardTellsWhatIsInsideThePlace() {
        assertThat(lines(run("조용한 호수", "고궁", answer("호수 PLACE_TYPE,조용함 MODIFIER", "LAKE", null, "1:t2W")))).containsExactly(
                "CONFIRMED 이 안에 있어요: 호수 “장소1 글이다.”",
                "UNCERTAIN 비슷한 말이 있어요: 조용함 “장소1 글이다.”");
    }

    @Test
    void nothingToShowOffersTheTypesLinkedInTheTableAndASimilarPlaceSaysWhatIsDifferent() {
        String answer = answer("시장 PLACE_TYPE,조용함 MODIFIER", "MARKET", null, "1:2D 2:2D");
        assertThat(run("조용한 시장", "쇼핑몰,고궁", answer).nextSearches()).singleElement().satisfies(option -> {
            assertThat(option.use()).isEqualTo(PreviousUse.SIMILAR_TYPES);
            assertThat(option.placeTypes()).containsExactly("STREET", "FOOD_STREET", "SHOPPING_MALL");
        });
        similarTypes = List.of("STREET", "FOOD_STREET", "SHOPPING_MALL");
        var similar = run("조용한 시장", "쇼핑몰,고궁", answer);
        assertThat(similar.items()).hasSize(1);
        assertThat(similar.message()).isEqualTo(LiliFixedLines.line(LiliFixedLines.Line.SIMILAR_FOUND).text());
        assertThat(lines(similar)).startsWith("CAUTION 비슷한 곳이에요: 시장은 아니고 쇼핑몰이에요");
        assertThat(run("캠핑장 추천", "고궁", answer("캠핑장 PLACE_TYPE", null, null, "1")).nextSearches()).isEmpty();
    }

    @Test
    void anUnknownSentenceNumberIsNotEvidence() {
        String answer = answer("조용함 MODIFIER,넓음 MODIFIER", null, null, "1:1D 2:1D").replace("1D2", "1D1");
        var response = run("조용하고 넓은 곳", "고궁,고궁", answer);
        assertThat(response.items()).extracting(card -> card.path("placeId").asLong()).as("장소 2가 장소 1의 문장을 댔다").containsExactly(1L);
    }

    @Test
    void aPlaceWithoutAReasonIsNotShownWhenTheUserToldABodyCondition() {
        walkableOnly = true;
        var response = run("공원 추천", "근린공원", answer("공원 PLACE_TYPE", "PARK", null, "1"));
        assertThat(response.items()).isEmpty();
        assertThat(response.dialogue()).containsExactly(LiliFixedLines.line(LiliFixedLines.Line.NO_WALKABLE_PLACE));
        assertThat(response.accessGuide()).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"모르겠어요", "{\"conditions\":[]}"})
    void aBrokenAnswerIsNotAskedAgain(String broken) {
        var response = run("조용한 곳", "고궁", broken);
        assertThat(response.items()).isEmpty();
        assertThat(response.message()).isEqualTo(LiliFixedLines.line(LiliFixedLines.Line.JUDGMENT_UNAVAILABLE).text());
        verify(llm, times(1)).chat(anyList(), anyList(), any(StructuredOutput.class));
    }

    @Test
    void fifteenPlacesAndTheUsersOwnWordsAreSent() throws Exception {
        run("조용한 곳", String.join(",", IntStream.range(0, 20).mapToObj(index -> "고궁").toList()), answer("조용함 MODIFIER", null, null, "1:1D"));
        ArgumentCaptor<List<LlmMessage>> messages = ArgumentCaptor.captor();
        verify(llm).chat(messages.capture(), anyList(), any(StructuredOutput.class));
        var input = mapper.readTree(messages.getValue().get(1).content());
        assertThat(input.path("message").asText()).isEqualTo("조용한 곳");
        assertThat(input.path("places")).hasSize(15);
    }

    /** 조건을 나누는 호출 하나 뒤에 검색 순위대로 5곳씩 묻고, 합친 답으로는 한 번에 물었을 때와 똑같이 정한다. */
    @Test
    void groupsOfFiveDecideTheSameAsOneCallWithTheSameGrades() {
        String categories = String.join(",", Collections.nCopies(12, "고궁"));
        String answer = answer("배 타기 CORE,조용함 MODIFIER", null, null, "1 2:1W 3 4 5 6:1D 7 8 9 10 11 12:1D2D");
        var single = run("조용히 배 타는 곳", categories, answer);
        method = DecisionMethod.GROUPS_OF_5;
        List<List<Long>> groups = answersInGroups(answer, given -> given);
        var grouped = run("조용히 배 타는 곳", categories, answer);
        assertThat(grouped.items()).extracting(card -> card.path("placeId").asLong()).containsExactly(12L, 6L, 2L);
        assertThat(lines(grouped)).isEqualTo(lines(single));
        assertThat(groups).containsExactlyInAnyOrder(List.of(1L, 2L, 3L, 4L, 5L), List.of(6L, 7L, 8L, 9L, 10L), List.of(11L, 12L));
    }

    @Test
    void aPlaceFromAnotherGroupIsIgnored() {
        method = DecisionMethod.GROUPS_OF_5;
        answersInGroups(answer("조용함 MODIFIER", null, null, "1 2 3 4 5 6:1D"), given -> given.contains(6L) ? given : List.of(1L, 2L, 3L, 4L, 6L));
        assertThat(run("조용한 곳", "고궁,고궁,고궁,고궁,고궁,고궁", null).items()).extracting(card -> card.path("placeId").asLong()).containsExactly(6L);
    }

    @Test
    void oneFailedGroupMeansNoRecommendationAndNothingIsAskedAgain() {
        method = DecisionMethod.GROUPS_OF_5;
        answersInGroups(answer("조용함 MODIFIER", null, null, "1:1D 2 3 4 5 6:1D"), given -> {
            if (given.contains(6L)) throw new IllegalStateException("호출 실패");
            return given;
        });
        var response = run("조용한 곳", "고궁,고궁,고궁,고궁,고궁,고궁", null);
        assertThat(response.items()).isEmpty();
        assertThat(response.message()).isEqualTo(LiliFixedLines.line(LiliFixedLines.Line.JUDGMENT_UNAVAILABLE).text());
        verify(llm, times(3)).chat(anyList(), anyList(), any(StructuredOutput.class));
    }

    /** @param answered 받은 장소 번호로 답할 장소 번호를 정한다. @return 묶음마다 받은 장소 번호 */
    private List<List<Long>> answersInGroups(
            String whole,
            UnaryOperator<List<Long>> answered
    ) {
        List<List<Long>> groups = Collections.synchronizedList(new ArrayList<>());
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenAnswer(call -> {
            ObjectNode answer = (ObjectNode) mapper.readTree(whole);
            if (call.getArgument(2, StructuredOutput.class).name().equals(LiliTurnContract.DECISION_CONDITIONS_NAME)) {
                return LlmTurn.builder().content(answer.without(List.of("places", "none")).toString()).build();
            }
            List<LlmMessage> messages = call.getArgument(0);
            var input = mapper.readTree(messages.get(1).content());
            List<Long> given = input.path("places").findValues("placeId").stream().map(JsonNode::asLong).toList();
            groups.add(given);
            assertThat(input.path("conditions")).hasSameSizeAs(answer.path("conditions"));
            var kept = mapper.createObjectNode();
            var places = kept.putArray("places");
            List<Long> told = answered.apply(given);
            answer.path("places").forEach(place -> {
                if (told.contains(place.path("placeId").asLong())) places.add(place);
            });
            kept.putArray("none");
            return LlmTurn.builder().content(kept.toString()).build();
        });
        return groups;
    }

    @Test
    void groupsOfFiveIsTheDefaultAndTheSettingChangesIt() {
        var runner = new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer());
        runner.run(context -> assertThat(context.getEnvironment().getProperty("travelmate.conversation.decision")).isEqualTo("GROUPS_OF_5"));
        // 나누어 묻는 호출도 한 번에 물을 때와 같은 모델과 추론 단계를 쓴다
        runner.run(context -> assertThat(List.of(LiliTurnContract.DECISION_NAME, LiliTurnContract.DECISION_CONDITIONS_NAME, LiliTurnContract.DECISION_GRADES_NAME)).allSatisfy(name -> {
            assertThat(context.getEnvironment().getProperty("openai.model-by-output")).contains(name + "=gpt-6-luna");
            assertThat(context.getEnvironment().getProperty("openai.reasoning-by-output")).contains(name + "=LOW");
        }));
        runner.withPropertyValues("CONVERSATION_DECISION=SINGLE_CALL")
                .run(context -> assertThat(context.getEnvironment().getProperty("travelmate.conversation.decision")).isEqualTo("SINGLE_CALL"));
        var staged = mock(RecommendationFlow.class);
        var single = mock(RecommendationFlow.class);
        when(staged.supports(DecisionMethod.STAGED)).thenReturn(true);
        when(single.supports(DecisionMethod.SINGLE_CALL)).thenReturn(true);
        when(single.supports(DecisionMethod.GROUPS_OF_5)).thenReturn(true);
        assertThat(new RecommendationFlows(List.of(staged, single), DecisionMethod.STAGED).selected()).isSameAs(staged);
        assertThat(new RecommendationFlows(List.of(staged, single), DecisionMethod.STAGED).offersNextSearches()).isFalse();
        assertThat(new RecommendationFlows(List.of(staged, single), DecisionMethod.GROUPS_OF_5).selected()).isSameAs(single);
        assertThat(new RecommendationFlows(List.of(staged, single), DecisionMethod.GROUPS_OF_5).offersNextSearches()).isTrue();
        assertThat(new RecommendationFlows(List.of(staged, single), DecisionMethod.SINGLE_CALL).selected()).isSameAs(single);
    }

    private static List<String> lines(ConversationResponse response) {
        return response.placeNotes().get(0).lines().stream().map(line -> line.kind() + " " + line.text()).toList();
    }

    private ConversationResponse run(
            String message,
            String categories,
            String answer
    ) {
        String[] category = categories.split(",");
        if (method == DecisionMethod.SINGLE_CALL) when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenReturn(LlmTurn.builder().content(answer).build());
        when(cards.findByIds(any())).thenReturn(IntStream.rangeClosed(1, category.length)
                .mapToObj(id -> new PlaceCard((long) id, category[id - 1], null, null, null))
                .collect(Collectors.toMap(PlaceCard::placeId, card -> card)));
        var types = new PlaceTypes(new LclsSystemCodeLookup(mapper), mapper, method);
        var lili = new LiliTurns(ConversationGenerationPipeline.defaults(llm), mapper);
        var reviews = new JudgmentReviews(List.of(new NearestReview()), JudgmentReviewScope.NEAREST);
        var shared = new RecommendationAnswer(reviews, null, null, null, null, null, new ConversationAnswerRenderer(mapper), mock(PlaceCoverageService.class), mapper);
        var inputs = new DecisionInputs(types, mapper);
        List<DecisionReading> readings = List.of(new SingleCallReading(lili, inputs), new GroupedReading(lili, inputs));
        return new SingleDecisionAnswer(reviews, new SingleDecision(readings, types, cards, containments, mapper, method), shared, types).execute(
                new ConversationRequest(message, null, List.of()),
                message,
                new RecommendationSearch.Found(new ConversationEvidencePreparation.Prepared(ConversationEvidencePreparation.State.READY,
                        ConversationTool.Name.SEARCH_PLACES, found(category.length)), null, walkableOnly, Map.of(), similarTypes),
                AppliedConditions.NONE,
                List.of(),
                selected -> {},
                confirmed -> {}
        );
    }

    private ConversationTool.Result found(int places) {
        var found = mapper.createArrayNode();
        var modelData = mapper.createObjectNode();
        var candidates = modelData.putArray("candidates");
        Map<String, CitationSource> sources = new LinkedHashMap<>();
        IntStream.rangeClosed(1, places).forEach(id -> {
            String text = "장소" + id + " 글이다.";
            found.addObject().put("placeId", id).put("name", "장소" + id).put("region", "서울").put("city", "종로");
            candidates.addObject().put("placeId", id).put("name", "장소" + id).putArray("selectedEvidence").addObject().put("evidenceId", "e" + id);
            var document = mapper.createObjectNode().put("chunk_id", "c").put("context_version", "v").put("source_id", "s" + id)
                    .put("source_version", "1").put("source_type", "tourapi").put("chunk_text", text);
            document.putObject("metadata").put("source_url", "");
            document.putObject("source_span").put("start", 0).put("end", text.length()).put("unit", "unicode_codepoint");
            document.putArray("place_refs").addObject().put("place_id", id).put("role", "subject");
            sources.put("e" + id, new CitationSource(id, new SearchEvidenceChunk(document)));
        });
        return ConversationTool.Result.builder().type(ResultType.PLACES).publicData(found).modelData(modelData).sources(sources).build();
    }

    private String answer(
            String conditions,
            String types,
            String excluded,
            String places
    ) {
        if (types != null) when(containments.findFound(any(), any())).thenReturn(Pattern.compile("(\\d+):t").matcher(places).results()
                .map(place -> Long.valueOf(place.group(1)))
                .collect(Collectors.toMap(Function.identity(), id -> List.of(new PlaceContainment(id, types, "장소" + id + " 글이다.")))));
        return "{\"conditions\":[%s],\"placeTypes\":[%s],\"excludedPlaceTypes\":[%s],\"places\":[%s],\"none\":[]}".formatted(
                Arrays.stream(conditions.split(",")).map(each -> {
                    int role = each.lastIndexOf(' ');
                    return "{\"text\":\"%s\",\"role\":\"%s\"}".formatted(each.substring(0, role), each.substring(role + 1));
                }).collect(Collectors.joining(",")),
                types == null ? "" : "\"" + types + "\"",
                excluded == null ? "" : "\"" + excluded + "\"",
                Arrays.stream(places.split(" ")).map(SingleDecisionAnswerTest::place).collect(Collectors.joining(",")));
    }

    private static String place(String place) {
        String[] parts = place.split(":");
        String said = parts.length == 1 ? "" : parts[1];
        String grades = Pattern.compile("\\d[DWA]").matcher(said).results()
                .map(grade -> "\"%s%s\"".formatted(grade.group(), parts[0])).collect(Collectors.joining(","));
        return "{\"placeId\":%s,\"inside\":[%s],\"grades\":[%s]}".formatted(parts[0], said.startsWith("i") ? parts[0] : "", grades);
    }
}
