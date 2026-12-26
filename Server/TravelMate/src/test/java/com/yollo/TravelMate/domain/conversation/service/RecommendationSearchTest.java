package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest.HistoryMessage;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest.HistoryRole;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationSearchPipeline;
import com.yollo.TravelMate.domain.conversation.tool.ConversationToolRegistry;
import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationQueryParser;
import com.yollo.TravelMate.domain.place.location.LocationSearchRequest;
import com.yollo.TravelMate.domain.place.location.LocationSearchService;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;

class RecommendationSearchTest {

    private final LocationQueryParser parser = mock(LocationQueryParser.class);
    private final LocationSearchService locations = mock(LocationSearchService.class);
    private final ConversationEvidencePreparation evidence = mock(ConversationEvidencePreparation.class);
    private final RecommendationSearch search = new RecommendationSearch(
            parser,
            locations,
            evidence,
            mock(PlaceConversationEvidence.class),
            mock(ConversationSearchPipeline.class),
            new ConversationToolRegistry(List.of()),
            mock(PlaceCardRepository.class),
            new ObjectMapper()
    );

    @ParameterizedTest
    @CsvSource(nullValues = "-", textBlock = """
            조용히 쉴 곳, CURRENT_LOCATION, -,     -,    조용히 쉴 관광지,             조용히 쉴 곳
            가볼 만한 곳, ADMIN_AREA,       -,     종로, 종로 부모님과 가기 좋은 관광지, 부모님과 가기 좋은 관광지
            가볼 만한 곳, NAMED_PLACE,      창경궁, -,    창경궁 산책할 곳,             산책할 곳
            가볼 만한 곳, NAMED_PLACE,      미타사, -,    미타사,                      가볼 만한 곳
            """)
    void theConditionSurvivesWhenTheLocationParserDropsIt(
            String semanticQuery,
            LocationType type,
            String name,
            String city,
            String routedQuery,
            String expected
    ) {
        var spoken = new LocationQuery(
                semanticQuery,
                new LocationQuery.Location(type, name, city),
                new LocationQuery.Range(null, null, null, null),
                List.of()
        );
        assertThat(RecommendationSearch.wantedPlace(spoken, routedQuery)).isEqualTo(expected);
    }

    /** 위치를 묻는 말에 이어 답하는 대화. 위치 분석이 놓치거나 도시로 볼 때 무엇으로 찾는지 본다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", textBlock = """
            서울역,                    -,        서울역,     NAMED_PLACE, 서울역
            서울역,                    -,        -,          NAMED_PLACE, 서울역
            가나다라마역,              -,        -,          NAMED_PLACE, 가나다라마역
            홍대입구역 근처,           홍대입구역, -,        NAMED_PLACE, 홍대입구역
            서울에서 조용한 곳,        -,        경복궁,     NONE,        -
            서울에서 조용한 곳,        서울,     경복궁,     NONE,        -
            다른 데는?,                -,        -,          NONE,        -
            """)
    void aLocationAnswerNeverTurnsIntoAWholeRegionSearch(
            String message,
            String parsedName,
            String nameInContext,
            LocationType expected,
            String expectedName
    ) {
        when(locations.isWholeRegion(any())).thenAnswer(call -> List.of("서울", "서울에서").contains(String.valueOf(call.<Object>getArgument(0))));
        when(parser.execute(any())).thenAnswer(call ->
                named(call.<LocationSearchRequest>getArgument(0).message().equals(message) ? parsedName : nameInContext));
        when(locations.search(any(), any())).thenThrow(new IllegalStateException("위치로 검색함"));
        when(evidence.prepare(any(), any(), any(), any())).thenThrow(new IllegalStateException("전체 지역에서 검색함"));
        var request = new ConversationRequest(message, null, List.of(new HistoryMessage(HistoryRole.ASSISTANT, "어디 근처에서 찾을까?")));

        assertThatThrownBy(() -> search.execute("owner", UUID.randomUUID(), request, "조용한 곳"))
                .hasMessage(expected == LocationType.NONE ? "전체 지역에서 검색함" : "위치로 검색함");
        if (expected == LocationType.NONE) return;
        var searched = ArgumentCaptor.forClass(LocationQuery.class);
        verify(locations).search(searched.capture(), any());
        assertThat(searched.getValue().location()).isEqualTo(new LocationQuery.Location(expected, expectedName, null));
    }

    private static LocationQuery named(String name) {
        return new LocationQuery("조용한 곳", new LocationQuery.Location(name == null ? LocationType.NONE : LocationType.NAMED_PLACE, name, null),
                new LocationQuery.Range(null, null, null, null), List.of());
    }

    @Test
    void theNoFeaturePhraseIsTheOneThePromptAsksFor() throws Exception {
        assertThat(new ClassPathResource("conversation/prompts/v1-location-query-system.txt").getContentAsString(StandardCharsets.UTF_8))
                .contains("\"" + LocationQueryParser.NO_FEATURE + "\"");
    }
}
