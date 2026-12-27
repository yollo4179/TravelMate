package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.plan.prompts.ContextPlanPromptFactory.CitationSource;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;
import com.yollo.TravelMate.domain.place.source.tourapi.classification.LclsSystemCodeLookup;

/** 장소 n의 문장은 하나고 번호도 n이다. 이름은 "가1", "나2"처럼 끝에 번호를 붙이고 종류는 분류로 정한다. */
class SingleDecisionAnswerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final PlaceCardRepository cards = mock(PlaceCardRepository.class);
    private boolean walkableOnly;

    /** 근거: 장소 번호:조건 번호와 +(맞음)나 -(반대). 예) 1:2+ */
    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
            # 질문 | 조건과 이름표 | 말한 종류 | 뺀 종류 | 장소 분류 | LLM의 답(추천 순서대로) | 보일 곳
            조용하고 넓은 곳 | 조용함 MODIFIER,넓음 MODIFIER | - | - | 고궁,고궁,고궁,고궁 | 1:1+ 2:1+2+ 3:2+ 4:1+2+ | 2 4 1
            조용하고 넓은 곳 | 조용함 MODIFIER,넓음 MODIFIER | - | - | 고궁,고궁,고궁 | 1:1+2- 2:2+ 3 | 2
            넓고 무료인 곳 | 넓음 MODIFIER,무료 BLOCKER | - | - | 고궁,고궁,고궁 | 1:1+ 2:2+ 3:1+2+ | 3 2 1
            조용한 공원 | 공원 PLACE_TYPE,조용함 MODIFIER | PARK | - | 근린공원,고궁,근린공원 | 2:2+ 3:2+ 1 | 3
            공원 추천 | 공원 PLACE_TYPE | PARK | - | 근린공원,고궁,근린공원 | 3 2 1 | 3 1
            공원 말고 조용한 곳 | 조용함 PURPOSE | - | PARK | 근린공원,고궁 | 1:1+ 2:1+ | 2
            기차역 구경 | 기차역 PLACE_TYPE | - | - | 고궁,고궁 | 1 2:1+ | 2
            아무 데나 | 둘러볼 거리가 있음 PURPOSE | - | - | 고궁,고궁 | 2 1 | 2 1
            조용한 곳 | 조용함 PURPOSE | - | - | 고궁,고궁 | 1:1+ 1:1+ 2:1+ 9:1+ | 2
            """)
    void theServerOnlyChecksFactsAndKeepsTheRest(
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
        assertThat(response.unconfirmed()).isNull();
        assertThat(response.partlyConfirmed()).isNull();
        verify(llm, times(1)).chat(anyList(), anyList(), any(StructuredOutput.class));
    }

    @Test
    void theCardTellsWhatWasFoundAndWhatWasNotEvenWhenItDecidesWhetherOneCanGo() {
        var response = run("유모차로 가기 좋은 조용한 공원", "근린공원", answer("공원 PLACE_TYPE,유모차로 다니기 좋음 BLOCKER,조용함 MODIFIER", "PARK", null, "1:3+"));
        assertThat(response.placeNotes()).singleElement().satisfies(note -> assertThat(note.lines()).extracting(line -> line.kind() + " " + line.text())
                .containsExactly("CONFIRMED 확인: 공원, 조용함", "UNVERIFIED 못 찾음: 유모차로 다니기 좋음", "REASON 소개 글에 이렇게 나와 있어: “장소1 글이다.”"));
        assertThat(response.dialogue()).extracting(cut -> cut.text()).containsExactly("1곳 골라 봤어. 확인하지 못한 점은 카드에 적어 뒀어.");
    }

    @Test
    void anUnknownSentenceNumberIsNotEvidence() {
        String answer = answer("조용함 PURPOSE,넓음 MODIFIER", null, null, "1:1+2+ 2:1+").replace("\"supports\":[2]", "\"supports\":[1]");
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
        run("조용한 곳", String.join(",", IntStream.range(0, 20).mapToObj(index -> "고궁").toList()), answer("조용함 PURPOSE", null, null, "1:1+"));
        ArgumentCaptor<List<LlmMessage>> messages = ArgumentCaptor.captor();
        verify(llm).chat(messages.capture(), anyList(), any(StructuredOutput.class));
        var input = mapper.readTree(messages.getValue().get(1).content());
        assertThat(input.path("message").asText()).isEqualTo("조용한 곳");
        assertThat(input.path("places")).hasSize(15);
    }

    @Test
    void theNewFlowIsOffUnlessTheSettingTurnsItOn() {
        var runner = new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer());
        runner.run(context -> assertThat(context.getEnvironment().getProperty("travelmate.conversation.decision")).isEqualTo("STAGED"));
        runner.withPropertyValues("CONVERSATION_DECISION=SINGLE_CALL")
                .run(context -> assertThat(context.getEnvironment().getProperty("travelmate.conversation.decision")).isEqualTo("SINGLE_CALL"));
        var staged = mock(RecommendationFlow.class);
        var single = mock(RecommendationFlow.class);
        when(staged.supports(DecisionMethod.STAGED)).thenReturn(true);
        when(single.supports(DecisionMethod.SINGLE_CALL)).thenReturn(true);
        assertThat(new RecommendationFlows(List.of(staged, single), DecisionMethod.STAGED).selected()).isSameAs(staged);
        assertThat(new RecommendationFlows(List.of(staged, single), DecisionMethod.SINGLE_CALL).selected()).isSameAs(single);
    }

    private ConversationResponse run(
            String message,
            String categories,
            String answer
    ) {
        String[] category = categories.split(",");
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenReturn(LlmTurn.builder().content(answer).build());
        when(cards.findByIds(any())).thenReturn(IntStream.rangeClosed(1, category.length)
                .mapToObj(id -> new PlaceCard((long) id, category[id - 1], null, null, null))
                .collect(Collectors.toMap(PlaceCard::placeId, card -> card)));
        var types = new PlaceTypes(new LclsSystemCodeLookup(mapper), mapper);
        var lili = new LiliTurns(ConversationGenerationPipeline.defaults(llm), mapper);
        var reviews = new JudgmentReviews(List.of(new NearestReview()), JudgmentReviewScope.NEAREST);
        var shared = new RecommendationAnswer(reviews, null, null, null, null, null, new ConversationAnswerRenderer(mapper), mock(PlaceCoverageService.class), mapper);
        return new SingleDecisionAnswer(reviews, new SingleDecision(lili, types, cards, mapper), shared).execute(
                new ConversationRequest(message, null, List.of()),
                message,
                new RecommendationSearch.Found(new ConversationEvidencePreparation.Prepared(ConversationEvidencePreparation.State.READY,
                        ConversationTool.Name.SEARCH_PLACES, found(category.length)), null, walkableOnly, Map.of()),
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

    private static String answer(
            String conditions,
            String types,
            String excluded,
            String places
    ) {
        return "{\"conditions\":[%s],\"placeTypes\":[%s],\"excludedPlaceTypes\":[%s],\"places\":[%s]}".formatted(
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
        String evidence = parts.length == 1 ? "" : Arrays.stream(parts[1].split("(?<=[+-])")).map(each -> "{\"condition\":%s,\"supports\":[%s],\"opposes\":[%s]}".formatted(
                each.charAt(0), each.endsWith("+") ? parts[0] : "", each.endsWith("-") ? parts[0] : "")).collect(Collectors.joining(","));
        return "{\"placeId\":%s,\"evidence\":[%s]}".formatted(parts[0], evidence);
    }
}
