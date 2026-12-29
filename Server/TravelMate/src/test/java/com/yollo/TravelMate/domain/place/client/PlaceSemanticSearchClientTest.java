package com.yollo.TravelMate.domain.place.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;

class PlaceSemanticSearchClientTest {

    private final PlaceSearchTransport transport = mock(PlaceSearchTransport.class);
    private final LegalDistrictRepository districts = mock(LegalDistrictRepository.class);
    private PlaceSemanticSearchClient client;

    @BeforeEach
    void setUp() {
        when(transport.supports(PlaceSearchTransport.Kind.GRPC)).thenReturn(true);
        client = new PlaceSemanticSearchClient(List.of(transport), districts, PlaceSearchTransport.Kind.GRPC);
    }

    @Test
    void kafkaReceivesOnlyTheRoutedQuery() {
        when(transport.supports(PlaceSearchTransport.Kind.KAFKA)).thenReturn(true);
        client = new PlaceSemanticSearchClient(List.of(transport), districts, PlaceSearchTransport.Kind.KAFKA);
        client.search("숲", null, null, null, 5, null, RankingMode.RERANKED, List.of(), "새소리가 들리는 숲");
        assertEquals("숲", sentQuery().query());
        assertNull(sentQuery().spokenQuery());
    }

    @Test
    void regionNamesAreSentAsDistrictCodes() {
        when(districts.findCodes("서울", "종로")).thenReturn(List.of("11110"));
        search("서울", "종로");
        assertEquals(List.of("11110"), sentQuery().legalDistrictCodes());
    }

    @Test
    void searchWithoutARegionHasNoDistrictCodes() {
        search(null, " ");
        assertEquals(List.of(), sentQuery().legalDistrictCodes());
        verify(districts, never()).findCodes(any(), any());
    }

    @Test
    void unknownRegionReturnsNothingInsteadOfPlacesFromOtherRegions() {
        when(districts.findCodes("부산", null)).thenReturn(List.of());
        assertEquals(List.of(), search("부산", null));
        verify(transport, never()).execute(any());
    }

    private List<?> search(
            String region,
            String city
    ) {
        return client.search("공원", region, city, null, 5, null, RankingMode.RERANKED);
    }

    private PlaceSearchQuery sentQuery() {
        ArgumentCaptor<PlaceSearchQuery> query = ArgumentCaptor.forClass(PlaceSearchQuery.class);
        verify(transport).execute(query.capture());
        return query.getValue();
    }
}
