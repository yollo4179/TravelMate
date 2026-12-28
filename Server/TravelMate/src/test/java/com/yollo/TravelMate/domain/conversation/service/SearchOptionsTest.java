package com.yollo.TravelMate.domain.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.Termination;
import com.yollo.TravelMate.domain.conversation.data.DialogueCut;
import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.conversation.data.RecommendationJobResponse;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousSearch;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation.PreviousUse;
import com.yollo.TravelMate.domain.conversation.data.SearchOption;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines;
import com.yollo.TravelMate.domain.conversation.pipeline.LiliFixedLines.Line;
import com.yollo.TravelMate.domain.conversation.repository.RecommendationJobRepository;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.data.result.PlaceCoverage;
import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.AppliedLocation;
import com.yollo.TravelMate.domain.place.location.LocationSearchStatus;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository.CatalogPlace;
import com.yollo.TravelMate.domain.place.service.PlaceCoverageService;
import com.yollo.TravelMate.domain.place.source.tourapi.classification.LclsSystemCodeLookup;
import com.yollo.TravelMate.domain.plan.data.response.PlanningResponse.JobStatus;

class SearchOptionsTest {
    private static final List<String> SIMILAR = List.of("STREET");
    private final ObjectMapper mapper = new ObjectMapper();
    private final RecommendationJobRepository jobs = mock(RecommendationJobRepository.class);
    private final RecommendationSearch searches = mock(RecommendationSearch.class);
    private final PlaceCardRepository cards = mock(PlaceCardRepository.class);
    private final PlaceCoverageService coverage = mock(PlaceCoverageService.class);
    private final PlaceTypes types = new PlaceTypes(new LclsSystemCodeLookup(mapper), mapper, DecisionMethod.SINGLE_CALL);
    private final SearchOptions options = new SearchOptions(jobs, searches, types, cards, coverage, mapper);

    /** 넓히는 단추는 앞의 것부터 쓸 수 있는 하나만, 비슷한 곳은 그런 곳이 있을 때만 보인다. 반경은 위치 안내에 들어 있다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", textBlock = """
            # 위치, 고른 구, 넓힐 반경, 찾은 곳, 비슷한 곳, 보일 단추
            NONE,        -,    -,    15, 3, NEXT_CANDIDATES SIMILAR_TYPES
            NONE,        -,    -,    15, 0, NEXT_CANDIDATES
            NONE,        -,    -,    14, 3, SIMILAR_TYPES
            NONE,        -,    -,    14, 0, -
            NONE,        종로, -,    15, 0, WHOLE_REGION
            ADMIN_AREA,  -,    -,    15, 3, WHOLE_REGION SIMILAR_TYPES
            NAMED_PLACE, -,    2000, 15, 0, -
            NAMED_PLACE, -,    -,    15, 0, -
            """)
    void onlyUsableSearchesAreOffered(
            LocationType location,
            String city,
            Integer wider,
            int found,
            long similarPlaces,
            String expected
    ) {
        when(searches.count(any(), any())).thenReturn(similarPlaces);
        when(coverage.current()).thenReturn(PlaceCoverage.UNKNOWN);
        var request = new ConversationRequest("조용한 시장", null, List.of()).withSearchContext(new PlaceSearchContext("서울", city, null, List.of(), null));

        var answered = options.execute(request, wanted(location), found(found, guide(location, wider)), nothing(guide(location, wider)), null);

        assertThat(answered.nextSearches()).extracting(option -> option.use().name()).containsExactlyElementsOf(names(expected));
        boolean canChoose = expected != null || wider != null;
        assertThat(answered.message()).isEqualTo(LiliFixedLines.line(canChoose ? Line.NOTHING_FITS : Line.NO_PLACE_MEETS_CONDITIONS).text());
        assertThat(answered.nextSearches()).filteredOn(option -> option.use() == PreviousUse.WHOLE_REGION)
                .allSatisfy(option -> assertThat(option.label()).isEqualTo("서울 전체로 넓혀서 찾기"));
        assertThat(answered.nextSearches()).filteredOn(option -> option.use() == PreviousUse.NEXT_CANDIDATES)
                .allSatisfy(option -> assertThat(option.seenPlaceIds()).hasSize(found));
    }

    /** 한 번 고른 것은 다시 보이지 않는다. 전체로 넓히면 범위가 달라졌으므로 새로 정한다. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", textBlock = """
            NEXT_CANDIDATES SIMILAR_TYPES, SIMILAR_TYPES,   NEXT_CANDIDATES
            NEXT_CANDIDATES SIMILAR_TYPES, NEXT_CANDIDATES, SIMILAR_TYPES
            NEXT_CANDIDATES,               NEXT_CANDIDATES, -
            WHOLE_REGION SIMILAR_TYPES,    WHOLE_REGION,    NEXT_CANDIDATES SIMILAR_TYPES
            """)
    void whatWasPressedIsNotOfferedAgain(
            String offered,
            PreviousUse use,
            String expected
    ) {
        UUID jobId = UUID.randomUUID();
        var before = nothing(null).toBuilder().nextSearches(names(offered).stream()
                .map(name -> new SearchOption(PreviousUse.valueOf(name), name, name.equals("SIMILAR_TYPES") ? SIMILAR : List.of(), List.of(1L, 2L))).toList()).build();
        when(jobs.get(jobId, "owner")).thenReturn(Optional.of(new RecommendationJobResponse(jobId, JobStatus.SUCCEEDED, "status", mapper.valueToTree(before), null, null)));
        when(searches.count(any(), any())).thenReturn(1L);
        when(coverage.current()).thenReturn(PlaceCoverage.UNKNOWN);
        when(cards.findActive()).thenReturn(List.of(new CatalogPlace(7, "가", "고궁"), new CatalogPlace(8, "나", "골목길, 문화거리")));
        var request = new ConversationRequest("조용한 시장", null, List.of()).withLocation(new SearchLocation(null, null, null, null, new PreviousSearch(jobId, use)));

        var pressed = options.pressed("owner", request).orElseThrow();

        assertThat(options.skipped(pressed.option())).isEqualTo(use == PreviousUse.SIMILAR_TYPES ? List.of(7L) : List.of(1L, 2L));
        assertThat(options.execute(request, wanted(LocationType.NONE), found(15, null), nothing(null), pressed).nextSearches())
                .extracting(option -> option.use().name()).containsExactlyElementsOf(names(expected));
    }

    @Test
    void aFailedDecisionOffersNothing() {
        var failed = nothing(null).toBuilder().termination(Termination.INVALID_RESPONSE).build();
        assertThat(options.execute(new ConversationRequest("조용한 시장", null, List.of()), wanted(LocationType.NONE), found(15, null), failed, null).nextSearches()).isEmpty();
    }

    private static List<String> names(String joined) {
        return joined == null ? List.of() : Arrays.asList(joined.split(" "));
    }

    private static LocationQuery wanted(LocationType type) {
        return new LocationQuery("조용한 시장", new LocationQuery.Location(type, null, null), new LocationQuery.Range(null, null, null, null), List.of());
    }

    private static LocationGuide guide(
            LocationType type,
            Integer wider
    ) {
        return type == LocationType.NONE ? null
                : new LocationGuide(LocationSearchStatus.OK, new AppliedLocation(type, "종로", type.hasRadius() ? 1000 : null, null), List.of(), wider, null);
    }

    private RecommendationSearch.Found found(
            int places,
            LocationGuide guide
    ) {
        var found = mapper.createArrayNode();
        IntStream.rangeClosed(1, places).forEach(id -> found.addObject().put("placeId", id));
        return new RecommendationSearch.Found(new ConversationEvidencePreparation.Prepared(ConversationEvidencePreparation.State.READY, ConversationTool.Name.SEARCH_PLACES,
                ConversationTool.Result.builder().type(ResultType.PLACES).publicData(found).modelData(mapper.createObjectNode()).build()), guide, false, Map.of());
    }

    private static ConversationResponse nothing(LocationGuide guide) {
        DialogueCut line = LiliFixedLines.line(Line.NO_PLACE_MEETS_CONDITIONS);
        return ConversationResponse.builder().type(ResultType.PLACES).message(line.text()).termination(Termination.COMPLETED)
                .location(guide).nextSearches(SearchOptions.similar(SIMILAR)).build();
    }
}
