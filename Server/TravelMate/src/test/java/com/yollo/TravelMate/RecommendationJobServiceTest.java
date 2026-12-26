package com.yollo.TravelMate;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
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
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;
import com.yollo.TravelMate.domain.plan.data.response.PlanningResponse.JobStatus;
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
    private final AtomicReference<String> searched = new AtomicReference<>();
    private final PlaceCoverageService coverage = mock(PlaceCoverageService.class);

    @BeforeEach
    void coverageUnknownUnlessATestSetsIt() {
        when(coverage.current()).thenReturn(PlaceCoverage.UNKNOWN);
    }

    @Test
    void searchesWithLilisQueryAndStoresHerLineWithTheCards() throws Exception {
        var stored = run("""
                {"facts":[],"talk":{"text":"조건에 딱 맞는 곳은 못 찾았어.","emotion":"SAD"}}""");
        assertEquals(QUERY, searched.get(), "retrieval uses LiLi's query, not the raw sentence");
        assertEquals("PLACES", stored.path("type").asText());
        assertEquals("LLM", stored.path("messageSource").asText());
        assertEquals(1, stored.path("dialogue").size());
        assertEquals("조건에 딱 맞는 곳은 못 찾았어.", stored.path("message").asText());
        assertEquals("SAD", stored.path("emotion").asText());
    }

    // Live runs: after a search LiLi suggested switching to Busan, which the place data does not hold.
    @Test
    void theExplanationKnowsWhichAreasAndKindsThePlaceDataHolds() throws Exception {
        when(coverage.current()).thenReturn(new PlaceCoverage(List.of(Sido.SEOUL), List.of("관광지")));
        run(EXPLANATION);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LlmMessage>> messages = ArgumentCaptor.forClass((Class<List<LlmMessage>>) (Class<?>) List.class);
        verify(llm).chat(messages.capture(), anyList(), any(StructuredOutput.class));
        String sent = messages.getValue().stream().map(LlmMessage::content).collect(Collectors.joining("\n"));
        assertTrue(sent.contains("\"searchCoverage\":{\"regions\":[\"서울\"],\"categories\":[\"관광지\"]}"));
    }

    // In dev the explanation took as long again as the search; the verified cards do not need to wait for it.
    @Test
    void theCardsAreStoredBeforeLiliIsAskedToExplainThem() throws Exception {
        var cards = mapper.readTree("[{\"placeId\":188,\"name\":\"서순라길\",\"region\":\"서울\",\"city\":\"종로\"}]");
        run(EXPLANATION, mapper.createObjectNode().set("candidates", mapper.createArrayNode()), cards,
                new ConversationRequest("왕실 가족이 살던 궁 찾아줘", null, List.of()));
        var order = inOrder(jobs, llm);
        var preview = ArgumentCaptor.forClass(String.class);
        order.verify(jobs).preview(any(), preview.capture());
        order.verify(llm).chat(anyList(), anyList(), any(StructuredOutput.class));
        var stored = mapper.readTree(preview.getValue());
        assertEquals("PLACES", stored.path("type").asText());
        assertEquals(cards, stored.path("items"));
        assertFalse(stored.has("dialogue"), "LiLi's words come only with the finished result");
    }

    @Test
    void aSearchWithoutCardsHasNothingToShowFirst() throws Exception {
        run(EXPLANATION);
        verify(jobs, never()).preview(any(), anyString());
    }

    private com.fasterxml.jackson.databind.JsonNode run(String recommendation) throws Exception {
        return run(recommendation, mapper.createObjectNode().set("candidates", mapper.createArrayNode()));
    }

    private com.fasterxml.jackson.databind.JsonNode run(
            String recommendation,
            com.fasterxml.jackson.databind.JsonNode modelData
    ) throws Exception {
        return run(recommendation, modelData, mapper.createArrayNode(),
                new ConversationRequest("왕실 가족이 살던 궁 찾아줘", null, List.of()));
    }

    @Test
    void realCardRegionsAndCompletedExactExclusionsReachTheFinalModelWithoutUncitableDescriptions() throws Exception {
        // c1 regression: all cards lack originals; the old prompt hid their regions and the completed exclusion.
        var cards = mapper.readTree("""
                [{"placeId":188,"name":"서순라길","region":"서울","city":"종로"},
                 {"placeId":272,"name":"안양암","region":"서울","city":"종로"}]
                """);
        var modelData = mapper.readTree("""
                {"searchCriteria":{"region":"서울","excludePlaceIds":[173,368]},"candidates":[
                 {"placeId":188,"name":"서순라길","description":"인용 불가 설명","selectedEvidence":[]},
                 {"placeId":272,"name":"안양암","selectedEvidence":[]}]}
                """);
        var request = new ConversationRequest("부산 해운대에서 찾아줘. 세 번째도 빼 줘.", null, List.of(),
                new PlaceSearchContext("서울", null, null, List.of(173L, 368L), null), ConversationIntent.AUTO,
                new DisplayedResult(UUID.randomUUID(), List.of(188L, 272L, 368L)));
        var stored = run(EXPLANATION, modelData, cards, request);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LlmMessage>> messages = ArgumentCaptor.forClass((Class<List<LlmMessage>>) (Class<?>) List.class);
        verify(llm).chat(messages.capture(), anyList(), any(StructuredOutput.class));
        String sent = messages.getValue().stream().map(LlmMessage::content).collect(Collectors.joining("\n"));
        assertTrue(sent.contains("\"returnedLocations\":[{\"region\":\"서울\",\"city\":\"종로\"}]"));
        assertTrue(sent.contains("\"exclusionStatus\":\"VERIFIED\""));
        assertTrue(sent.contains("\"excludedDisplayedPositions\":[3]"));
        assertFalse(sent.contains("인용 불가 설명"));
        assertEquals(cards, stored.path("data"), "execution facts do not rewrite the actual search result");
    }

    private com.fasterxml.jackson.databind.JsonNode run(
            String recommendation,
            com.fasterxml.jackson.databind.JsonNode modelData,
            com.fasterxml.jackson.databind.JsonNode cards,
            ConversationRequest request
    ) throws Exception {
        when(jobs.insert(any(), anyString(), any(), anyString())).thenReturn(true);
        when(jobs.get(any(), anyString())).thenAnswer(invocation -> Optional.of(new RecommendationJobResponse(
                invocation.getArgument(0), JobStatus.QUEUED, "status", null, null, null)));
        when(llm.chat(anyList(), anyList(), any(StructuredOutput.class)))
                .thenReturn(LlmTurn.builder().content(recommendation).build());
        var evidence = new ConversationEvidencePreparation(List.of(new ConversationEvidenceStrategy() {
            @Override
            public boolean supports(ConversationToolRegistry registry) {
                return true;
            }

            @Override
            public ConversationTool.Result prepare(String userUid, UUID turnKey, ConversationRequest request,
                                                   ConversationToolRegistry registry) {
                searched.set(request.message());
                return ConversationTool.Result.builder().type(ResultType.PLACES).publicData(cards)
                        .modelData(modelData).build();
            }

            @Override
            public ConversationTool.Name source() {
                return ConversationTool.Name.SEARCH_PLACES;
            }
        }));
        var lili = new LiliTurns(ConversationGenerationPipeline.defaults(llm), mapper);
        var parser = mock(LocationQueryParser.class);
        when(parser.execute(any())).thenReturn(new LocationQuery("왕실 가족이 살던 궁",
                new LocationQuery.Location(LocationType.NONE, null, null), new LocationQuery.Range(null, null, null, null), List.of()));
        var searches = new RecommendationSearch(parser, mock(LocationSearchService.class), evidence,
                mock(PlaceConversationEvidence.class), mock(ConversationSearchPipeline.class), new ConversationToolRegistry(List.of()),
                mock(PlaceCardRepository.class), mapper);
        var service = new RecommendationJobService(jobs, searches,
                new RecommendationAnswer(new RecommendationJudge(lili, mapper), new RecommendationExplainer(lili, mapper),
                        new ConversationAnswerRenderer(mapper), coverage, mapper),
                mock(KakaoAnchorDetails.class), mapper);
        var queued = service.submit("owner", UUID.randomUUID(), request, QUERY);
        assertEquals(ResultType.RECOMMENDATION_JOB, queued.type());
        var result = ArgumentCaptor.forClass(String.class);
        verify(jobs, timeout(5000)).update(any(), eq(JobStatus.SUCCEEDED), result.capture(), isNull());
        verify(llm).chat(anyList(), eq(List.of()), argThat(output -> output.name().equals(LiliTurnContract.RECOMMENDATION_NAME)));
        return mapper.readTree(result.getValue());
    }
}
