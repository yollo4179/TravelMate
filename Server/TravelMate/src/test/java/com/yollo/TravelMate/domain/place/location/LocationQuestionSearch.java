package com.yollo.TravelMate.domain.place.location;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmClient;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.domain.place.client.PlaceSearchTransport;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.repository.AnchorPlaceRepository;
import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;
import com.yollo.TravelMate.domain.route.client.StraightLineWalkTimeProvider;
import com.yollo.TravelMate.domain.route.client.WalkTimeClient;
import com.yollo.TravelMate.domain.route.client.WalkTimeProvider;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

/** 평가용: 위치 질문 하나를, 이미 나눠 둔 답과 추정 도보 시간으로 앱의 위치 검색에 보낸다. 유료 호출은 없다. */
public final class LocationQuestionSearch {

    private LocationQuestionSearch() {}

    public static LocationSearchResponse execute(
            JsonNode question,
            JsonNode parsedAnswer,
            PlaceSemanticSearchClient search,
            JdbcTemplate jdbc
    ) {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(any(), any(), any())).thenReturn(LlmTurn.builder().content(parsedAnswer.toString()).build());
        var places = new AnchorPlaceRepository(jdbc);
        return new LocationSearchService(
                new LocationQueryParser(llm, new ObjectMapper(), new DefaultResourceLoader(), true),
                List.of(new CurrentLocationResolver(PlaceSearchTransport.Kind.GRPC),
                        // 평가 질문의 기준 위치는 모두 장소 DB에 있다.
                        new NamedPlaceResolver(places, mock(KakaoAnchorFinder.class), PlaceSearchTransport.Kind.GRPC),
                        new SelectedPlaceResolver(places), new AdminAreaResolver(), new NoLocationResolver()),
                new LocationRangePolicy(500, 1000, 2000, List.of(500, 1000, 2000, 3000)),
                places,
                new LegalDistrictRepository(jdbc),
                search,
                new WalkTimeClient(List.of(new StraightLineWalkTimeProvider()), WalkTimeProvider.Kind.STRAIGHT_LINE)
        ).execute(request(question));
    }

    static LocationSearchRequest request(JsonNode question) {
        JsonNode current = question.path("request").path("current_location");
        JsonNode selected = question.path("request").path("selected_place");
        return new LocationSearchRequest(
                question.path("query").asText(),
                question.path("filters").path("region").asText(),
                current.isObject() ? GeoPoint.of(current.path("lat").asDouble(), current.path("lon").asDouble()) : null,
                selected.isObject() ? selected.path("place_id").asLong() : null
        );
    }
}
