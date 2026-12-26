package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Termination;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.place.data.result.PlaceCoverage;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;
import com.yollo.TravelMate.domain.plan.prompts.ContextPlanPromptFactory.CitationSource;

/** 장소마다 문장이 둘이다. 장소 n의 문장 번호는 2n-1(장소 설명), 2n(후기). */
class RecommendationAnswerTest {
    private static final String TALK = "{\"text\":\"마음에 드는 데 있어?\",\"emotion\":\"HAPPY\"}";
    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient llm = mock(LlmClient.class);
    private final PlaceCoverageService coverage = mock(PlaceCoverageService.class);
    private final List<String> sent = new ArrayList<>();
    private final List<ConversationTool.Result> shownFirst = new ArrayList<>();

    @BeforeEach
    void coverageUnknown() {
        when(coverage.current()).thenReturn(PlaceCoverage.UNKNOWN);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            // supports, opposes, LLM의 답, 서버의 판정
            "1, -, MET, MET",
            "-, 2, UNMET, UNMET",
            "-, -, NO_EVIDENCE, NO_EVIDENCE",
            "1, 2, MET, CONFLICTING",        // 근거가 엇갈리면 LLM이 충족이라고 해도 엇갈림
            "1, 2, UNMET, CONFLICTING",
            "-, -, MET, NO_EVIDENCE",        // 근거 번호 없는 충족은 믿지 않는다
            "-, 2, MET, NO_EVIDENCE",
            "3, -, MET, NO_EVIDENCE",        // 다른 장소의 문장
            "99, -, MET, NO_EVIDENCE",       // 없는 번호
            "1, 99, MET, NO_EVIDENCE"        // 하나라도 없는 번호면 그 판정을 버린다
    })
    void theServerDecidesTheVerdictFromTheCitedSentences(
            String supports,
            String opposes,
            String answered,
            RecommendationJudge.Verdict expected
    ) throws Exception {
        var answer = judgment(place(1, supports, opposes, answered), place(2, "3", null, "MET"));
        var judged = RecommendationJudge.judged(mapper.readTree(answer), RecommendationEvidence.of(found(2)));
        assertThat(judged.get(0).conditions().get(0).verdict()).isEqualTo(expected);
    }

    @Test
    void anUnknownPlaceOrAPlaceAnsweredTwiceIsNotTrusted() throws Exception {
        var answer = judgment(place(77, "1", null, "MET"), place(1, "1", null, "MET"), place(1, null, "2", "UNMET"));
        var judged = RecommendationJudge.judged(mapper.readTree(answer), RecommendationEvidence.of(found(2)));
        assertThat(judged).extracting(entry -> entry.place().placeId()).containsExactly(1L, 2L);
        assertThat(judged).allMatch(entry -> entry.has(RecommendationJudge.Verdict.NO_EVIDENCE));
    }

    @Test
    void anUnmetPlaceIsRemovedAndTheNextRankFillsUpToThree() {
        var response = run(5,
                judgment(place(1, null, "2", "UNMET"), place(2, "3", null, "MET"), place(3, "5", null, "MET"),
                        place(4, "7", null, "MET"), place(5, "9", null, "MET")),
                explanation("{\"placeId\":2,\"kind\":\"REASON\",\"evidenceIds\":[3],\"text\":\"조용한 숲길이 있어요.\"}"));
        assertThat(placeIds(response)).containsExactly(2L, 3L, 4L);
        assertThat(shownFirst).hasSize(1);
        assertThat(shownFirst.get(0).publicData()).isEqualTo(response.data());
        assertThat(sent.get(1)).doesNotContain("장소1").doesNotContain("장소5").contains("장소2");
        assertThat(response.modelTurns()).isEqualTo(2);
        // LLM이 고른 번호의 원문을 서버가 붙인다.
        var reason = response.placeNotes().get(0).lines().get(0);
        assertThat(reason.text()).isEqualTo("조용한 숲길이 있어요.");
        assertThat(reason.citations()).extracting(ConversationResponse.Citation::quote).containsExactly("장소2 소개 문장이다.");
    }

    @Test
    void fewerThanThreeAreRecommendedWhenOthersDoNotMeetTheConditions() {
        var response = run(3,
                judgment(place(1, null, "2", "UNMET"), place(2, "3", null, "MET"), place(3, null, "6", "UNMET")),
                explanation(""));
        assertThat(placeIds(response)).containsExactly(2L);
    }

    @Test
    void nothingIsRecommendedOrExplainedWhenEveryPlaceIsUnmet() {
        var response = run(1, judgment(place(1, null, "2", "UNMET")));
        assertThat(response.items()).isEmpty();
        assertThat(shownFirst).isEmpty();
        assertThat(sent).hasSize(1);
        assertThat(response.message()).isEqualTo(LiliFixedLines.line(LiliFixedLines.Line.NO_PLACE_MEETS_CONDITIONS).text());
    }

    @Test
    void anUnverifiedConditionIsSaidToBeUnverifiedAndAConflictIsAlwaysTold() {
        var response = run(2,
                judgment(place(1, null, null, "NO_EVIDENCE"), place(2, "3", "4", "MET")),
                // LLM이 엇갈림을 숨기고 맞다고만 말한 경우.
                explanation("{\"placeId\":2,\"kind\":\"REASON\",\"evidenceIds\":[3],\"text\":\"조용해요.\"}"));
        assertThat(lines(response, 0)).containsExactly("UNVERIFIED 확인하지 못했어요: 조용함");
        assertThat(lines(response, 1)).containsExactly("CAUTION 이 조건은 이야기가 엇갈려요: 조용함. 반대되는 말은 “장소2 다녀온 글이다.”");
        assertThat(response.placeNotes().get(1).lines().get(0).citations()).hasSize(2);
    }

    @Test
    void anInconvenienceIsToldInOneLineEvenWhenTheModelForgetsIt() {
        var judged = judgment(place(1, "1", null, "MET").replace("\"inconvenience\":[]", "\"inconvenience\":[2]"));
        var forgotten = run(1, judged, explanation("{\"placeId\":1,\"kind\":\"REASON\",\"evidenceIds\":[1],\"text\":\"조용해요.\"}"));
        assertThat(lines(forgotten, 0)).containsExactly("REASON 조용해요.", "CAUTION 후기에 이렇게 나와 있어요: “장소1 다녀온 글이다.”");
        var told = run(1, judged, explanation("""
                {"placeId":1,"kind":"REASON","evidenceIds":[1],"text":"조용해요."},
                {"placeId":1,"kind":"CAUTION","evidenceIds":[2],"text":"후기에서 붐빈다고 해요."}"""));
        assertThat(lines(told, 0)).containsExactly("REASON 조용해요.", "CAUTION 후기에서 붐빈다고 해요.");
    }

    @Test
    void aFactCitingAnotherPlacesSentenceIsDroppedAndTheOriginalIsQuotedInstead() {
        var response = run(2,
                judgment(place(1, "1", null, "MET"), place(2, "3", null, "MET")),
                explanation("{\"placeId\":1,\"kind\":\"REASON\",\"evidenceIds\":[3],\"text\":\"지어낸 말이에요.\"}"));
        assertThat(lines(response, 0)).containsExactly("REASON 장소 설명에 이렇게 나와 있어요: “장소1 소개 문장이다.”");
    }

    @Test
    void aCautionThatOnlyTellsTheFavourableSideIsReplaced() {
        var response = run(1,
                judgment(place(1, "1", "2", "MET")),
                explanation("{\"placeId\":1,\"kind\":\"CAUTION\",\"evidenceIds\":[1],\"text\":\"조용하다고 해요.\"}"));
        assertThat(lines(response, 0)).containsExactly("CAUTION 이 조건은 이야기가 엇갈려요: 조용함. 반대되는 말은 “장소1 다녀온 글이다.”");
    }

    @Test
    void theTalkIsOneSentenceWithoutPlaceNames() {
        var met = judgment(place(1, "1", null, "MET"));
        var long2 = run(1, met, "{\"facts\":[],\"talk\":{\"text\":\"같이 볼까? 여기 야경이 좋아.\",\"emotion\":\"HAPPY\"}}");
        assertThat(long2.dialogue()).extracting(cut -> cut.text()).containsExactly("같이 볼까?");
        var named = run(1, met, "{\"facts\":[],\"talk\":{\"text\":\"장소1 정말 조용해!\",\"emotion\":\"HAPPY\"}}");
        assertThat(named.message()).isEqualTo(LiliFixedLines.line(LiliFixedLines.Line.RECOMMENDATION_READY).text());
    }

    @Test
    void aBrokenJudgmentShowsAtMostThreeCardsWithoutAnyClaim() {
        var response = run(5, "{\"conditions\":[]}");
        assertThat(placeIds(response)).containsExactly(1L, 2L, 3L);
        assertThat(response.termination()).isEqualTo(Termination.INVALID_RESPONSE);
        assertThat(response.placeNotes()).isEmpty();
    }

    @Test
    void aBrokenExplanationStillTellsReasonsAndConflictsFromTheOriginals() {
        var response = run(2, judgment(place(1, "1", null, "MET"), place(2, "3", "4", "MET")), "not json");
        assertThat(response.termination()).isEqualTo(Termination.INVALID_RESPONSE);
        assertThat(lines(response, 0)).containsExactly("REASON 장소 설명에 이렇게 나와 있어요: “장소1 소개 문장이다.”");
        assertThat(lines(response, 1)).containsExactly("CAUTION 이 조건은 이야기가 엇갈려요: 조용함. 반대되는 말은 “장소2 다녀온 글이다.”");
    }

    private ConversationResponse run(
            int places,
            String... answers
    ) {
        sent.clear();
        shownFirst.clear();
        var remaining = new ArrayList<>(List.of(answers));
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenAnswer(invocation -> {
            List<LlmMessage> messages = invocation.getArgument(0);
            sent.add(messages.get(messages.size() - 1).content());
            return LlmTurn.builder().content(remaining.remove(0)).build();
        });
        var lili = new LiliTurns(ConversationGenerationPipeline.defaults(llm), mapper);
        return new RecommendationAnswer(new RecommendationJudge(lili, mapper), new RecommendationExplainer(lili, mapper),
                new ConversationAnswerRenderer(mapper), coverage, mapper).execute(
                new ConversationRequest("조용한 곳 찾아줘", null, List.of()),
                "조용한 곳",
                new ConversationEvidencePreparation.Prepared(ConversationEvidencePreparation.State.READY,
                        ConversationTool.Name.SEARCH_PLACES, found(places)),
                shownFirst::add
        );
    }

    private ConversationTool.Result found(int places) {
        var cards = mapper.createArrayNode();
        var modelData = mapper.createObjectNode();
        var candidates = modelData.putArray("candidates");
        Map<String, CitationSource> sources = new LinkedHashMap<>();
        for (int placeId = 1; placeId <= places; placeId++) {
            cards.addObject().put("placeId", placeId).put("name", "장소" + placeId).put("region", "서울").put("city", "종로");
            var evidence = candidates.addObject().put("placeId", placeId).put("name", "장소" + placeId).putArray("selectedEvidence");
            addEvidence(evidence, sources, placeId, "tourapi", "장소" + placeId + " 소개 문장이다.");
            addEvidence(evidence, sources, placeId, "web_excerpt", "장소" + placeId + " 다녀온 글이다.");
        }
        return ConversationTool.Result.builder().type(ResultType.PLACES).publicData(cards).modelData(modelData).sources(sources).build();
    }

    private void addEvidence(
            com.fasterxml.jackson.databind.node.ArrayNode evidence,
            Map<String, CitationSource> sources,
            int placeId,
            String sourceType,
            String text
    ) {
        String evidenceId = placeId + "-" + sourceType;
        evidence.addObject().put("evidenceId", evidenceId);
        var document = mapper.createObjectNode().put("chunk_id", "c").put("context_version", "v").put("source_id", "s-" + evidenceId)
                .put("source_version", "1").put("source_type", sourceType).put("chunk_text", text);
        document.putObject("source_span").put("start", 0).put("end", text.length()).put("unit", "unicode_codepoint");
        document.putArray("place_refs").addObject().put("place_id", placeId).put("role", "subject");
        sources.put(evidenceId, new CitationSource(placeId, new SearchEvidenceChunk(document)));
    }

    private static String judgment(String... places) {
        return "{\"conditions\":[\"조용함\"],\"places\":[" + String.join(",", places) + "]}";
    }

    private static String place(
            long placeId,
            String supports,
            String opposes,
            String verdict
    ) {
        return """
                {"placeId":%d,"judgments":[{"condition":1,"supports":[%s],"opposes":[%s],"verdict":"%s"}],"inconvenience":[]}"""
                .formatted(placeId, supports == null ? "" : supports, opposes == null ? "" : opposes, verdict);
    }

    private static String explanation(String facts) {
        return "{\"facts\":[" + facts + "],\"talk\":" + TALK + "}";
    }

    private static List<Long> placeIds(ConversationResponse response) {
        return response.items().stream().map(card -> card.path("placeId").asLong()).toList();
    }

    private static List<String> lines(
            ConversationResponse response,
            int index
    ) {
        return response.placeNotes().get(index).lines().stream().map(line -> line.kind() + " " + line.text()).toList();
    }
}
