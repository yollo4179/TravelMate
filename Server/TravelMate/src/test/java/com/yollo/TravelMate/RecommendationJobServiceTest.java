package com.yollo.TravelMate;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousUse;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousSearch;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation;
import com.yollo.TravelMate.domain.conversation.data.BodyHandling;
import com.yollo.TravelMate.domain.conversation.data.RemainingWish;
import com.yollo.TravelMate.domain.conversation.data.SearchMemory;
import com.yollo.TravelMate.domain.plan.prompts.ContextPlanPromptFactory.CitationSource;
import com.yollo.TravelMate.domain.place.data.result.SearchEvidenceChunk;
import com.yollo.TravelMate.domain.conversation.service.RerankerSupportCheck;
import com.yollo.TravelMate.domain.conversation.service.SupportCheck;
import com.yollo.TravelMate.domain.conversation.service.PartlyConfirmedPlaces;
import com.yollo.TravelMate.domain.conversation.service.SkippedModifiers;
import com.yollo.TravelMate.domain.conversation.service.SupportCheckMethod;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliPrompts;
import com.yollo.TravelMate.ai.rerank.base.RerankClient;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmMessage;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.base.StructuredOutput;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationSearchPipeline;
import com.yollo.TravelMate.domain.conversation.service.KakaoAnchorDetails;
import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationQueryParser;
import com.yollo.TravelMate.domain.place.location.LocationSearchService;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationIntent;
import com.yollo.TravelMate.domain.conversation.data.DisplayedResult;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.data.RecommendationJobResponse;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationGenerationPipeline;
import com.yollo.TravelMate.domain.conversation.repository.RecommendationJobRepository;
import com.yollo.TravelMate.domain.conversation.service.*;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.conversation.tool.ConversationToolRegistry;
import com.yollo.TravelMate.domain.place.data.internal.Sido;
import com.yollo.TravelMate.domain.place.data.result.PlaceCoverage;
import com.yollo.TravelMate.domain.place.data.internal.WalkablePlace;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.repository.WalkablePlaceRepository;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;
import com.yollo.TravelMate.domain.plan.data.response.PlanningResponse.JobStatus;
import java.util.Map;
import java.util.HashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RecommendationJobServiceTest {
    private static final String QUERY = "종로 조선 왕실 궁궐";
    private static final String EXPLANATION = """
            {"facts":[],"talk":{"text":"마음 가는 데 있어?","emotion":"HAPPY"}}""";
    private final ObjectMapper mapper = new ObjectMapper();
    private final RecommendationJobRepository jobs = mock(RecommendationJobRepository.class);
    private final LlmClient llm = mock(LlmClient.class);
    private JsonNode previousResult;
    private boolean checksBodyCondition;
    private boolean guidesBody;
    private String mobility;
    private String bodyCondition;
    private String verdict = "MET";
    private final AtomicReference<String> searched = new AtomicReference<>();
    private final PlaceCoverageService coverage = mock(PlaceCoverageService.class);

    @BeforeEach
    void coverageUnknownUnlessATestSetsIt() {
        when(coverage.current()).thenReturn(PlaceCoverage.UNKNOWN);
    }

    @Test
    void searchesWithLilisQueryAndStoresTheResultLineWithTheCards() throws Exception {
        var stored = run(cards("서순라길"));
        assertEquals(QUERY, searched.get(), "retrieval uses LiLi's query, not the raw sentence");
        assertEquals("PLACES", stored.path("type").asText());
        assertEquals(1, stored.path("dialogue").size());
        assertEquals("찾아본 곳 중에는 확인된 곳이 1곳뿐이야.", stored.path("message").asText());
        assertEquals("GUIDING", stored.path("emotion").asText());
        verify(llm, times(2)).chat(anyList(), eq(List.of()), any(StructuredOutput.class));
    }

    // Live runs: after a search LiLi suggested switching to Busan, which the place data does not hold.
    @Test
    void theExplanationKnowsWhichAreasAndKindsThePlaceDataHolds() throws Exception {
        when(coverage.current()).thenReturn(new PlaceCoverage(List.of(Sido.SEOUL), List.of("관광지")));
        run(cards("서순라길"));
        String sent = sentToExplain();
        assertTrue(sent.contains("\"searchCoverage\":{\"regions\":[\"서울\"],\"categories\":[\"관광지\"]}"));
    }

    // In dev the explanation took as long again as the search; the verified cards do not need to wait for it.
    @Test
    void theCardsAreStoredBeforeLiliIsAskedToExplainThem() throws Exception {
        var cards = cards("서순라길");
        run(cards);
        var order = inOrder(jobs, llm);
        var preview = ArgumentCaptor.forClass(String.class);
        order.verify(llm).chat(anyList(), anyList(), argThat(output -> output.name().equals(LiliTurnContract.JUDGMENT_NAME)));
        order.verify(jobs).preview(any(), preview.capture());
        order.verify(llm).chat(anyList(), anyList(), argThat(output -> output.name().equals(LiliTurnContract.RECOMMENDATION_NAME)));
        var stored = mapper.readTree(preview.getValue());
        assertEquals("PLACES", stored.path("type").asText());
        assertEquals(cards, stored.path("items"));
        assertFalse(stored.has("dialogue"), "LiLi's words come only with the finished result");
    }

    @Test
    void aSearchWithoutCardsNeedsNoLlmAndHasNothingToShowFirst() throws Exception {
        var stored = run(cards());
        verify(jobs, never()).preview(any(), anyString());
        verifyNoInteractions(llm);
        assertEquals(LiliFixedLines.line(LiliFixedLines.Line.NO_RESULTS).text(), stored.path("message").asText());
    }

    @Test
    void realCardRegionsAndCompletedExactExclusionsReachTheFinalModelWithoutUncitableDescriptions() throws Exception {
        var cards = cards("서순라길", "안양암");
        var request = new ConversationRequest("부산 해운대에서 찾아줘. 세 번째도 빼 줘.", null, List.of(),
                new PlaceSearchContext("서울", null, null, List.of(173L, 368L), null), ConversationIntent.AUTO,
                new DisplayedResult(UUID.randomUUID(), List.of(1L, 2L, 368L)));
        var stored = run(cards, request);
        String sent = sentToExplain();
        assertTrue(sent.contains("\"returnedLocations\":[{\"region\":\"서울\",\"city\":\"종로\"}]"));
        assertTrue(sent.contains("\"exclusionStatus\":\"VERIFIED\""));
        assertTrue(sent.contains("\"excludedDisplayedPositions\":[3]"));
        assertFalse(sent.contains("인용 불가 설명"));
        assertEquals(cards, stored.path("data"), "execution facts do not rewrite the actual search result");
    }

    /** 이동이 힘들 수도 있는 사람과 가는 질문만 다닐 수 있다고 적힌 곳에서 찾는다. 확인하지 못했으면 몸 상태를 말하지 않은 질문처럼 찾는다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", delimiter = '|', value = {
            "-                                                                                                      | 그대로",
            "{\"company\":\"SAME_OR_UNSAID\",\"body_condition\":null,\"hard_to_move\":\"NO\",\"rest_message\":null,\"rest_query\":null} | 그대로",
            "{\"company\":\"SAME_OR_UNSAID\",\"body_condition\":\"임신\",\"hard_to_move\":\"YES\",\"rest_message\":\"궁 알려줘\",\"rest_query\":\"서울 궁\"} | 좁힘",
            "{\"company\":\"SAME_OR_UNSAID\",\"body_condition\":\"배가 부른\",\"hard_to_move\":\"MAYBE\",\"rest_message\":\"궁 알려줘\",\"rest_query\":\"서울 궁\"} | 좁힘",
            "답이 아님 | 그대로"
    })
    void onlyAQuestionWithSomeoneWhoStrugglesToMoveIsNarrowed(
            String answer,
            String expected
    ) throws Exception {
        checksBodyCondition = answer != null;
        bodyCondition = answer;
        var history = List.of(new ConversationRequest.HistoryMessage(ConversationRequest.HistoryRole.USER, "임신한 아내랑 갈 거야"));
        var stored = run(cards("서순라길"), new ConversationRequest("왕실 가족이 살던 궁 찾아줘", null, history));

        boolean narrowed = expected.equals("좁힘");
        assertEquals(narrowed ? "서울 궁" : QUERY, searched.get());
        assertEquals(narrowed, stored.path("items").get(0).path("walkableFact").asText().contains("출입구까지 턱이 없음"));
        assertEquals(narrowed, says(stored, LiliFixedLines.Line.WALKABLE_CHECK_AGAIN));
        assertTrue(stored.path("accessGuide").isNull() || stored.path("accessGuide").isMissingNode());
        assertEquals(!narrowed, judgedMessages().stream().anyMatch(message -> message.content().contains("임신한 아내")));
        verify(jobs).remember(any(), any(), any(), eq(narrowed ? new RemainingWish("궁 알려줘", "서울 궁") : null), eq(narrowed ? BodyHandling.NARROWED : BodyHandling.NONE));
    }

    /** 앞에서 좁혀 찾았으면 다른 사람과 간다고 하기 전까지, 확인하지 못했을 때도 좁혀 찾는다. 좁히지 않았으면 되풀이해도 좁히지 않는다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "true,  REPEAT,        CHANGED,        true",
            "true,  KEEP_LOCATION, SAME_OR_UNSAID, true",
            "true,  CONTEXT,       SAME_OR_UNSAID, true",
            "true,  KEEP_LOCATION, CHANGED,        false",
            "true,  CONTEXT,       CHANGED,        false",
            "true,  CONTEXT,       -,              true",
            "false, REPEAT,        -,              false",
            "false, CONTEXT,       SAME_OR_UNSAID, false"
    })
    void aFollowUpStaysNarrowedUntilTheCompanyChanges(
            boolean narrowedBefore,
            PreviousUse use,
            String company,
            boolean narrowed
    ) throws Exception {
        checksBodyCondition = true;
        bodyCondition = company == null ? "답이 아님"
                : "{\"company\":\"%s\",\"body_condition\":null,\"hard_to_move\":\"NO\",\"rest_message\":null,\"rest_query\":null}".formatted(company);
        when(jobs.findMemory(any(), eq("owner"))).thenReturn(Optional.of(
                new SearchMemory("궁 알려줘", QUERY, null, null, null, wanted("궁"), null, narrowedBefore ? new RemainingWish("궁 알려줘", QUERY) : null,
                        narrowedBefore ? BodyHandling.NARROWED : BodyHandling.NONE)));
        var stored = run(cards("서순라길"), new ConversationRequest("궁 알려줘", null, List.of())
                .withLocation(new SearchLocation(null, null, null, null, new PreviousSearch(UUID.randomUUID(), use))));

        assertEquals(narrowed, says(stored, LiliFixedLines.Line.WALKABLE_CHECK_AGAIN));
        verify(jobs).remember(any(), any(), any(), eq(narrowed ? new RemainingWish("궁 알려줘", QUERY) : null), eq(narrowed ? BodyHandling.NARROWED : BodyHandling.NONE));
    }

    /** 답을 못 받으면 한 번만 더 묻는다. */
    @Test
    void theBodyConditionIsAskedOnceMoreWhenTheAnswerFails() throws Exception {
        checksBodyCondition = true;
        bodyCondition = "답이 아님";
        run(cards("서순라길"));
        verify(llm, times(2)).chat(anyList(), anyList(), argThat(output -> output.name().equals(LiliTurnContract.BODY_CONDITION_NAME)));
    }

    /** 다닐 수 있다고 적힌 곳 중에 이유를 인용할 수 있는 데가 없으면 어느 구역에도 채우지 않고 찾아볼 누리집을 알린다. */
    @Test
    void nothingElseFillsANarrowedSearchWithoutAMatch() throws Exception {
        checksBodyCondition = true;
        bodyCondition = "{\"company\":\"SAME_OR_UNSAID\",\"body_condition\":\"임신\",\"hard_to_move\":\"YES\",\"rest_message\":\"궁 알려줘\",\"rest_query\":\"서울 궁\"}";
        verdict = "NO_EVIDENCE";
        var stored = run(cards("서순라길"));

        assertTrue(stored.path("items").isEmpty());
        assertFalse(stored.path("unconfirmed").isObject() || stored.path("partlyConfirmed").isObject());
        assertTrue(says(stored, LiliFixedLines.Line.NO_WALKABLE_PLACE));
        assertEquals("https://access.visitkorea.or.kr", stored.path("accessGuide").path("url").asText());
    }

    /** 휠체어와 유모차가 아닌 몸 상태를 말한 질문만 찾지 않고 안내한다. 확인하지 못했으면 몸 상태를 말하지 않은 질문처럼 찾는다. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"mobility\":\"NONE\",\"rest_message\":null,\"rest_query\":null} | false",
            "{\"mobility\":\"WHEELCHAIR_OR_STROLLER\",\"rest_message\":null,\"rest_query\":null} | false",
            "{\"mobility\":\"OTHER\",\"rest_message\":\"궁 보러 가고 싶어\",\"rest_query\":\"서울 궁\"} | true",
            "답이 아님 | false"
    })
    void onlyABodyConditionQuestionIsGuidedInsteadOfSearched(
            String answer,
            boolean guided
    ) throws Exception {
        guidesBody = true;
        mobility = answer;
        var stored = run(cards("서순라길"));

        assertEquals(guided ? null : QUERY, searched.get());
        assertEquals(guided, stored.path("accessGuide").path("canIgnoreBodyCondition").asBoolean());
        assertEquals(guided ? 0 : 1, stored.path("items").size());
        assertFalse(says(stored, LiliFixedLines.Line.BODY_CONDITION_IGNORED));
        verify(jobs).remember(any(), any(), any(), eq(guided ? new RemainingWish("궁 보러 가고 싶어", "서울 궁") : null), eq(guided ? BodyHandling.GUIDED : BodyHandling.NONE));
    }

    /** 단추를 누른 뒤에는 다시 안내하지 않고, 앞 대화의 몸 상태도 LLM에 넘기지 않는다. 새로 말한 몸 상태만 다시 안내한다. */
    @ParameterizedTest
    @CsvSource({
            "WITHOUT_BODY_CONDITION, GUIDED,  OTHER, IGNORED",
            "REPEAT,                 IGNORED, OTHER, IGNORED",
            "REPEAT,                 GUIDED,  OTHER, GUIDED",
            "CONTEXT,                IGNORED, NONE,  IGNORED",
            "CONTEXT,                IGNORED, OTHER, GUIDED"
    })
    void afterDroppingTheBodyConditionTheSearchGoesOn(
            PreviousUse use,
            BodyHandling before,
            String need,
            BodyHandling after
    ) throws Exception {
        guidesBody = true;
        mobility = "{\"mobility\":\"" + need + "\",\"rest_message\":\"궁 알려줘\",\"rest_query\":\"서울 궁\"}";
        when(jobs.findMemory(any(), eq("owner"))).thenReturn(Optional.of(
                new SearchMemory("궁 알려줘", QUERY, null, null, null, wanted("궁"), null, new RemainingWish("궁 알려줘", QUERY), before)));
        var history = List.of(new ConversationRequest.HistoryMessage(ConversationRequest.HistoryRole.USER, "임신한 아내랑 갈 궁 알려줘"));
        var stored = run(cards("서순라길"), new ConversationRequest("궁 알려줘", null, history)
                .withLocation(new SearchLocation(null, null, null, null, new PreviousSearch(UUID.randomUUID(), use))));

        verify(jobs).remember(any(), any(), any(), any(), eq(after));
        assertEquals(after == BodyHandling.GUIDED, stored.path("accessGuide").isObject());
        assertEquals(after == BodyHandling.IGNORED, says(stored, LiliFixedLines.Line.BODY_CONDITION_IGNORED));
        if (after == BodyHandling.IGNORED) assertTrue(judgedMessages().stream().noneMatch(message -> message.content().contains("임신한 아내")));
    }

    /** 확인된 곳이 없던 검색을 그대로 다시 물으면 앞 답을 쓰고, 바뀐 것이 있으면 다시 찾는다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {"-, false", "2000, true"})
    void theSameQuestionGetsTheSameAnswerWhenNothingWasConfirmed(
            Integer radius,
            boolean searchedAgain
    ) throws Exception {
        previousResult = mapper.readTree("{\"message\":\"확인된 곳이 없어.\",\"unconfirmed\":{\"items\":[]}}");
        when(jobs.findMemory(any(), eq("owner"))).thenReturn(Optional.of(new SearchMemory("조용한 곳", QUERY, null, null, null, wanted("조용한 곳"), null)));
        var stored = run(cards("서순라길"), new ConversationRequest("조용한 곳", null, List.of())
                .withLocation(new SearchLocation(null, null, null, radius, new PreviousSearch(UUID.randomUUID(), PreviousUse.REPEAT))));

        assertEquals(!searchedAgain, stored.equals(previousResult));
        assertEquals(searchedAgain, searched.get() != null);
    }

    private static LocationQuery wanted(String query) {
        return new LocationQuery(query, new LocationQuery.Location(LocationType.NONE, null, null),
                new LocationQuery.Range(null, null, null, null), List.of());
    }

    private static boolean says(
            JsonNode stored,
            LiliFixedLines.Line line
    ) {
        return stored.path("dialogue").findValuesAsText("text").contains(LiliFixedLines.line(line).text());
    }

    private ArrayNode cards(String... names) {
        var cards = mapper.createArrayNode();
        for (String name : names) cards.addObject().put("placeId", cards.size()).put("name", name).put("region", "서울").put("city", "종로");
        return cards;
    }

    private String sentToExplain() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LlmMessage>> messages = ArgumentCaptor.forClass((Class<List<LlmMessage>>) (Class<?>) List.class);
        verify(llm).chat(messages.capture(), anyList(), argThat(output -> output.name().equals(LiliTurnContract.RECOMMENDATION_NAME)));
        return messages.getValue().stream().map(LlmMessage::content).collect(Collectors.joining("\n"));
    }

    @SuppressWarnings("unchecked")
    private List<LlmMessage> judgedMessages() {
        ArgumentCaptor<List<LlmMessage>> messages = ArgumentCaptor.forClass((Class<List<LlmMessage>>) (Class<?>) List.class);
        verify(llm).chat(messages.capture(), anyList(), argThat(output -> output.name().equals(LiliTurnContract.JUDGMENT_NAME)));
        return messages.getValue();
    }

    private JsonNode run(ArrayNode cards) throws Exception {
        return run(cards, new ConversationRequest("왕실 가족이 살던 궁 찾아줘", null, List.of()));
    }

    /** 장소마다 근거 문장이 하나 있고, 판정은 모두 충족이다. */
    private JsonNode run(
            ArrayNode cards,
            ConversationRequest request
    ) throws Exception {
        var modelData = mapper.createObjectNode();
        modelData.putObject("searchCriteria").put("region", "서울").putArray("excludePlaceIds").add(173).add(368);
        var candidates = modelData.putArray("candidates");
        var judged = mapper.createObjectNode();
        judged.putArray("conditions").add("왕실이 살던 궁");
        var judgedPlaces = judged.putArray("places");
        Map<String, CitationSource> sources = new HashMap<>();
        cards.forEach(card -> {
            long placeId = card.path("placeId").asLong();
            candidates.addObject().put("placeId", placeId).put("name", card.path("name").asText()).put("description", "인용 불가 설명")
                    .putArray("selectedEvidence").addObject().put("evidenceId", "e" + placeId);
            var document = mapper.createObjectNode().put("chunk_id", "c").put("context_version", "v").put("source_id", "s" + placeId)
                    .put("source_version", "1").put("source_type", "tourapi").put("chunk_text", "왕실 가족이 살던 궁이다.");
            document.putObject("source_span").put("start", 0).put("end", 14).put("unit", "unicode_codepoint");
            document.putArray("place_refs").addObject().put("place_id", placeId).put("role", "subject");
            sources.put("e" + placeId, new CitationSource(placeId, new SearchEvidenceChunk(document)));
            var place = judgedPlaces.addObject().put("placeId", placeId);
            var judgment = place.putArray("judgments").addObject().put("condition", 1).put("verdict", verdict);
            var supports = judgment.putArray("supports");
            if (verdict.equals("MET")) supports.add(placeId);
            judgment.putArray("opposes");
            place.putArray("inconvenience");
        });
        when(jobs.insert(any(), anyString(), any(), anyString())).thenReturn(true);
        when(jobs.get(any(), anyString())).thenAnswer(invocation -> Optional.of(new RecommendationJobResponse(
                invocation.getArgument(0), JobStatus.QUEUED, "status", previousResult, null, null)));
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class))).thenAnswer(call -> LlmTurn.builder()
                .content(switch (call.<StructuredOutput>getArgument(2).name()) {
                    case LiliTurnContract.JUDGMENT_NAME -> judged.toString();
                    case LiliTurnContract.BODY_CONDITION_NAME -> bodyCondition;
                    case LiliTurnContract.BODY_GUIDE_NAME -> mobility;
                    default -> EXPLANATION;
                }).build());
        var evidence = new ConversationEvidencePreparation(List.of(new ConversationEvidenceStrategy() {
            @Override
            public boolean supports(ConversationToolRegistry registry) {
                return true;
            }

            @Override
            public ConversationTool.Result prepare(String userUid, UUID turnKey, ConversationRequest request,
                                                   ConversationToolRegistry registry, String spokenQuery) {
                searched.set(request.message());
                return ConversationTool.Result.builder().type(ResultType.PLACES).publicData(cards)
                        .modelData(modelData).sources(sources).build();
            }

            @Override
            public ConversationTool.Name source() {
                return ConversationTool.Name.SEARCH_PLACES;
            }
        }));
        var reranker = mock(RerankClient.class);
        when(reranker.<Object>rerank(anyString(), anyList(), any())).thenAnswer(call -> call.<List<Object>>getArgument(1).stream()
                .map(sentence -> new RerankClient.Scored<>(sentence, 0.9f)).toList());
        var check = new RerankerSupportCheck(reranker, 0.01);
        var lili = new LiliTurns(ConversationGenerationPipeline.defaults(llm), mapper);
        var parser = mock(LocationQueryParser.class);
        when(parser.execute(any(), any())).thenReturn(new LocationQuery("왕실 가족이 살던 궁",
                new LocationQuery.Location(LocationType.NONE, null, null), new LocationQuery.Range(null, null, null, null), List.of()));
        var closures = mock(VisitClosures.class);
        when(closures.execute(any())).thenReturn(new VisitClosures.Closed(List.of(), Map.of(), Map.of()));
        var walkable = mock(WalkablePlaceRepository.class);
        when(walkable.findAll()).thenReturn(StreamSupport.stream(cards.spliterator(), false).map(card -> card.path("placeId").asLong())
                .collect(Collectors.toMap(id -> id, id -> new WalkablePlace(id, WalkablePlace.Basis.OFFICIAL, "출입구까지 턱이 없음"))));
        var searches = new RecommendationSearch(parser, mock(LocationSearchService.class), evidence,
                mock(PlaceConversationEvidence.class), mock(ConversationSearchPipeline.class), new ConversationToolRegistry(List.of()),
                mock(PlaceCardRepository.class), closures, walkable, mock(RepeatedQuestions.class), mapper, RecommendationSearch.QueryMode.ROUTED);
        var calls = new RetriedCalls(java.time.Duration.ofSeconds(5));
        var answers = new RecommendationAnswer(new JudgmentReviews(List.of(new NearestReview()), JudgmentReviewScope.NEAREST), new RecommendationJudge(lili, mapper), new SupportCheck(List.of(check), SupportCheckMethod.RERANKER, mapper), new SkippedModifiers(null, null, null, null, mapper, false), new PartlyConfirmedPlaces(null, null, null, null, null, mapper, false, false, java.time.Duration.ZERO), new RecommendationExplainer(lili, check, mapper),
                        new ConversationAnswerRenderer(mapper), coverage, mapper);
        var service = new RecommendationJobService(jobs, searches, new BodyCondition(lili, mapper, calls, checksBodyCondition), new BodyGuide(lili, mapper, calls, guidesBody),
                answers, new RecommendationFlows(List.of(answers), DecisionMethod.STAGED),
                mock(SearchOptions.class),
                mock(KakaoAnchorDetails.class), mapper);
        var queued = service.submit("owner", UUID.randomUUID(), request, QUERY);
        assertEquals(ResultType.RECOMMENDATION_JOB, queued.type());
        var result = ArgumentCaptor.forClass(String.class);
        verify(jobs, timeout(5000)).update(any(), eq(JobStatus.SUCCEEDED), result.capture(), isNull());
        return mapper.readTree(result.getValue());
    }
}
