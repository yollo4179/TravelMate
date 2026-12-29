package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest.HistoryMessage;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest.HistoryRole;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousSearch;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousUse;
import com.yollo.TravelMate.domain.conversation.data.SearchMemory;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationSearchPipeline;
import com.yollo.TravelMate.domain.conversation.tool.ConversationToolRegistry;
import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationQueryParser;
import com.yollo.TravelMate.domain.place.location.LocationSearchRequest;
import com.yollo.TravelMate.domain.place.location.LocationSearchService;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.repository.WalkablePlaceRepository;

class RecommendationSearchTest {

    private final LocationQueryParser parser = mock(LocationQueryParser.class);
    private final LocationSearchService locations = mock(LocationSearchService.class);
    private final ConversationEvidencePreparation evidence = mock(ConversationEvidencePreparation.class);
    private final VisitClosures closures = mock(VisitClosures.class);
    private final WalkablePlaceRepository walkable = mock(WalkablePlaceRepository.class);
    private final RecommendationSearch search = searchWith(RecommendationSearch.QueryMode.ROUTED);

    private RecommendationSearch searchWith(RecommendationSearch.QueryMode mode) {
        return new RecommendationSearch(
                parser,
                locations,
                evidence,
                mock(PlaceConversationEvidence.class),
                mock(ConversationSearchPipeline.class),
                new ConversationToolRegistry(List.of()),
                mock(PlaceCardRepository.class),
                closures,
                walkable,
                mock(RepeatedQuestions.class),
                new ObjectMapper(),
                mode
        );
    }

    @Test
    void onlyTheEnabledModeSendsTheOriginalWordsWithoutLocationTerms() {
        var request = new ConversationRequest("별빛역 근처 도보 5분 안에 새소리를 들을 수 있는 숲", null, List.of());
        var wanted = named("별빛역");
        assertThat(search.spokenQuery(request, wanted)).isNull();
        var enabled = searchWith(RecommendationSearch.QueryMode.ROUTED_AND_SPOKEN);
        assertThat(enabled.spokenQuery(request, wanted)).isEqualTo("새소리를 들을 수 있는 숲");
        assertThat(enabled.spokenQuery(request.withMessage("별빛역 근처"), wanted)).isNull();
        assertThat(enabled.spokenQuery(request.withMessage("별빛역에서 37.123, 126.456 근처 나무가 많은 숲"), wanted))
                .isEqualTo("나무가 많은 숲");
        assertThat(enabled.spokenQuery(request.withMessage("갈대가 흔들리는 곳"), named(null)))
                .isEqualTo("갈대가 흔들리는 곳");
    }

    @BeforeEach
    void nothingIsClosed() {
        when(closures.execute(any())).thenReturn(new VisitClosures.Closed(List.of(), Map.of(), Map.of()));
    }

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
            음... 서울역이요,          -,        -,          NAMED_PLACE, 서울역
            그럼 서울역 쪽으로,        -,        -,          NAMED_PLACE, 서울역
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
        when(parser.execute(any(), any())).thenAnswer(call ->
                named(call.<LocationSearchRequest>getArgument(0).message().equals(message) ? parsedName : nameInContext));
        when(locations.search(any(), any())).thenThrow(new IllegalStateException("위치로 검색함"));
        when(evidence.prepare(any(), any(), any(), any())).thenThrow(new IllegalStateException("전체 지역에서 검색함"));
        var request = new ConversationRequest(message, null, List.of(new HistoryMessage(HistoryRole.ASSISTANT, "어디 근처에서 찾을까?")));

        assertThatThrownBy(() -> search.execute("owner", UUID.randomUUID(), request, "조용한 곳", search.understand("owner", request, "조용한 곳", null), false))
                .hasMessage(expected == LocationType.NONE ? "전체 지역에서 검색함" : "위치로 검색함");
        if (expected == LocationType.NONE) return;
        var searched = ArgumentCaptor.forClass(LocationQuery.class);
        verify(locations).search(searched.capture(), any());
        assertThat(searched.getValue().location()).isEqualTo(new LocationQuery.Location(expected, expectedName, null));
    }

    /** 위치로 찾든 전체에서 찾든 가려는 날 닫는 곳은 후보를 고르기 전에 뺀다. 사용자가 빼 달라고 한 곳과 섞지 않는다. */
    @Test
    void placesClosedOnTheVisitAreExcludedBeforeTheSearch() {
        when(closures.execute(any())).thenReturn(new VisitClosures.Closed(List.of(34L), Map.of(), Map.of()));
        when(locations.search(any(), any())).thenThrow(new IllegalStateException("위치로 검색함"));
        when(evidence.prepare(any(), any(), any(), any())).thenThrow(new IllegalStateException("전체 지역에서 검색함"));
        var request = new ConversationRequest("조용한 곳", null, List.of()).withExcludedPlaces(List.of(7L));

        assertThatThrownBy(() -> search.execute("owner", UUID.randomUUID(), request, "조용한 곳", named(null), false)).hasMessage("전체 지역에서 검색함");
        assertThatThrownBy(() -> search.execute("owner", UUID.randomUUID(), request, "조용한 곳", named("창경궁"), false)).hasMessage("위치로 검색함");

        var everywhere = ArgumentCaptor.forClass(ConversationRequest.class);
        var nearby = ArgumentCaptor.forClass(LocationSearchRequest.class);
        verify(evidence).prepare(any(), any(), everywhere.capture(), any());
        verify(locations).search(any(), nearby.capture());
        assertThat(everywhere.getValue().searchContext().excludePlaceIds()).containsExactly(7L, 34L);
        assertThat(nearby.getValue().excludePlaceIds()).containsExactly(7L, 34L);
        assertThat(request.searchContext().excludePlaceIds()).containsExactly(7L);
    }

    /** 구에서 이름으로 뺀 곳이 전체로 넓혔다고 다시 나오지 않는다. */
    @Test
    void theWholeRegionIsSearchedWithoutThePlacesDroppedByName() {
        var previous = new SearchLocation.PreviousSearch(UUID.randomUUID(), SearchLocation.PreviousUse.WHOLE_REGION);
        var request = new ConversationRequest("종로구에서 창경궁 말고 조용한 곳", null, List.of()).withLocation(new SearchLocation(null, null, null, null, previous));
        var before = new LocationQuery("조용한 곳", new LocationQuery.Location(LocationType.ADMIN_AREA, null, "종로"),
                new LocationQuery.Range(null, null, null, null), List.of("창경궁"));
        when(locations.named(List.of("창경궁"))).thenReturn(List.of(5L));
        when(evidence.prepare(any(), any(), any(), any())).thenThrow(new IllegalStateException("전체 지역에서 검색함"));

        var wanted = search.understand("owner", request, "조용한 곳", new SearchMemory(request.message(), "조용한 곳", null, null, null, before, List.of()));

        assertThatThrownBy(() -> search.execute("owner", UUID.randomUUID(), request, "조용한 곳", wanted, false)).hasMessage("전체 지역에서 검색함");
        var everywhere = ArgumentCaptor.forClass(ConversationRequest.class);
        verify(evidence).prepare(any(), any(), everywhere.capture(), any());
        assertThat(everywhere.getValue().searchContext().excludePlaceIds()).containsExactly(5L);
    }

    /** 몸 상태를 말했으면 다닐 수 있다고 적히지 않은 곳도 후보를 고르기 전에 뺀다. */
    @Test
    void placesWithoutAWalkableFactAreDroppedBeforeTheSearch() {
        when(closures.execute(any())).thenReturn(new VisitClosures.Closed(List.of(34L), Map.of(), Map.of()));
        when(walkable.findUnconfirmedIds()).thenReturn(List.of(34L, 50L));
        when(locations.search(any(), any())).thenThrow(new IllegalStateException("위치로 검색함"));
        when(evidence.prepare(any(), any(), any(), any())).thenThrow(new IllegalStateException("전체 지역에서 검색함"));
        var request = new ConversationRequest("임신한 아내랑 갈 조용한 곳", null, List.of());

        assertThatThrownBy(() -> search.execute("owner", UUID.randomUUID(), request, "조용한 곳", named(null), true)).hasMessage("전체 지역에서 검색함");
        assertThatThrownBy(() -> search.execute("owner", UUID.randomUUID(), request, "조용한 곳", named("창경궁"), true)).hasMessage("위치로 검색함");

        var everywhere = ArgumentCaptor.forClass(ConversationRequest.class);
        var nearby = ArgumentCaptor.forClass(LocationSearchRequest.class);
        verify(evidence).prepare(any(), any(), everywhere.capture(), any());
        verify(locations).search(any(), nearby.capture());
        assertThat(everywhere.getValue().searchContext().excludePlaceIds()).containsExactly(34L, 50L);
        assertThat(nearby.getValue().excludePlaceIds()).containsExactly(34L, 50L);
    }

    /** 첫 말에서도 위치 분석이 역 이름을 놓칠 때가 있다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", textBlock = """
            서울역 근처,                  서울역
            오늘 삼각지역 주변 조용한 곳, 삼각지역
            이 지역 근처 조용한 곳,       -
            서울 전역에서 조용한 곳,      -
            """)
    void aStationSaidInTheFirstQuestionIsNotLost(
            String message,
            String station
    ) {
        when(parser.execute(any(), any())).thenReturn(named(null));

        assertThat(search.understand("owner", new ConversationRequest(message, null, List.of()), "관광지", null).location().name()).isEqualTo(station);
    }

    /** 위치만 바꾸거나 범위만 말하면 말하지 않은 조건과 범위는 앞 추천의 것을 쓴다. 새 질문에는 가져오지 않는다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", textBlock = """
            강남역 쪽은?,                  CONTEXT,       NAMED_PLACE,      강남역,     가볼 만한 곳, -,    조용한 곳, 강남역,     2000
            음... 서울역이요,              CONTEXT,       NAMED_PLACE,      서울역,     가볼 만한 곳, -,    조용한 곳, 서울역,     2000
            1.5km 안으로 찾아줘,           CONTEXT,       CURRENT_LOCATION, -,          가볼 만한 곳, 1500, 조용한 곳, 홍대입구역, 1500
            내 근처 1.5km 안에 산책할 곳,  CONTEXT,       CURRENT_LOCATION, -,          산책할 곳,    1500, 산책할 곳, -,          1500
            강남역에 아이와 갈 곳,         CONTEXT,       NAMED_PLACE,      강남역,     아이와 갈 곳, -,    아이와 갈 곳, 강남역,  -
            홍대입구역에 아이와 갈 곳,     CONTEXT,       NAMED_PLACE,      홍대입구역, 아이와 갈 곳, -,    아이와 갈 곳, 홍대입구역, 2000
            더 조용한 데로,                KEEP_LOCATION, NONE,             -,          더 조용한 곳, -,    더 조용한 곳, 홍대입구역, 2000
            """)
    void whatTheUserLeavesOutComesFromTheSearchBefore(
            String message,
            PreviousUse use,
            LocationType parsedType,
            String parsedName,
            String parsedFeature,
            Integer parsedMeters,
            String expectedFeature,
            String expectedName,
            Integer expectedMeters
    ) {
        when(locations.canKeepRange(any())).thenReturn(true);
        when(parser.execute(any(), any())).thenReturn(new LocationQuery(parsedFeature, new LocationQuery.Location(parsedType, parsedName, null),
                new LocationQuery.Range(parsedMeters, null, null, null), List.of()));
        var before = new LocationQuery("조용한 곳", new LocationQuery.Location(LocationType.NAMED_PLACE, "홍대입구역", null),
                LocationQuery.Range.within(2000), List.of());

        var wanted = search.understand("owner", after(message, use), "강남역 근처", memory(before));

        assertThat(wanted.semanticQuery()).isEqualTo(expectedFeature);
        assertThat(wanted.location().name()).isEqualTo(expectedName);
        assertThat(wanted.range().distanceMeters()).isEqualTo(expectedMeters);
    }

    /** 위치를 거절하고 장소로 답하면 앞에서 말한 조건으로 그 장소 근처를 찾는다. */
    @Test
    void anAnswerAfterTheDeniedPositionKeepsTheConditionSaidBefore() {
        when(parser.execute(any(), any())).thenReturn(new LocationQuery("가볼 만한 곳", new LocationQuery.Location(LocationType.NAMED_PLACE, "서울역", null),
                new LocationQuery.Range(null, null, null, null), List.of()));
        var before = new LocationQuery("조용히 쉴 곳", new LocationQuery.Location(LocationType.CURRENT_LOCATION, null, null),
                new LocationQuery.Range(null, null, null, "근처"), List.of());

        var wanted = search.understand("owner", after("음... 서울역이요", PreviousUse.CONTEXT), "서울역 근처", memory(before));

        assertThat(wanted.location().name()).isEqualTo("서울역");
        assertThat(wanted.semanticQuery()).isEqualTo("조용히 쉴 곳");
    }

    /** "내 근처"에서 위치를 허락한 뒤나 선택지를 고른 뒤에는 이미 분석한 말을 다시 분석하지 않는다. */
    @Test
    void theSameQuestionIsNotAnalyzedTwice() {
        var before = new LocationQuery("조용히 쉴 곳", new LocationQuery.Location(LocationType.CURRENT_LOCATION, null, null),
                new LocationQuery.Range(null, null, null, "근처"), List.of());

        assertThat(search.understand("owner", after("내 근처에서 조용히 쉴 곳", PreviousUse.REPEAT), "조용히 쉴 곳", memory(before))).isEqualTo(before);
        verifyNoInteractions(parser);
    }

    private static ConversationRequest after(
            String message,
            PreviousUse use
    ) {
        return new ConversationRequest(message, null, List.of())
                .withLocation(new SearchLocation(null, null, null, null, new PreviousSearch(UUID.randomUUID(), use)));
    }

    private static SearchMemory memory(LocationQuery wanted) {
        return new SearchMemory("홍대입구역 근처에서 조용한 곳", "홍대입구역 조용한 곳", null, null, null, wanted, null);
    }

    /** 몸 상태를 말해 검색 문장을 바꿔도 위치, 범위, 빼 달라는 곳은 말한 그대로다. */
    @Test
    void aChangedQueryKeepsTheSpokenLocation() {
        var spoken = new LocationQuery("임신한 아내와 갈 곳", new LocationQuery.Location(LocationType.NAMED_PLACE, "서울역", null),
                LocationQuery.Range.within(1500), List.of("남산"));
        assertThat(RecommendationSearch.wanting(spoken, "서울역 근처 평지에서 쉴 수 있는 곳")).isEqualTo(
                new LocationQuery("평지에서 쉴 수 있는 곳", spoken.location(), spoken.range(), spoken.excludePlaceNames()));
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

    /** 분류만 적힌 문장은 추천 이유가 아니고, 분류로 시작해도 볼거리를 말하면 이유가 된다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "고궁, '고궁.', true",
            "고궁, '관광지.', true",
            "'타워 / 전망대', '타워 / 전망대.', true",
            "-, '관광지', true",
            "고궁, '고궁의 단풍이 곱다.', false",
            "고궁, '전망대.', false"
    })
    void aSentenceThatOnlyNamesTheCategoryIsNotAReason(
            String category,
            String sentence,
            boolean categoryOnly
    ) {
        assertThat(RecommendationSearch.categoryOnly(category).matcher(sentence).find()).isEqualTo(categoryOnly);
    }
}
