package com.yollo.TravelMate.domain.conversation.service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationSearchPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.SearchModule;
import com.yollo.TravelMate.domain.conversation.service.ConversationEvidencePreparation.Prepared;
import com.yollo.TravelMate.domain.conversation.service.ConversationEvidencePreparation.State;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.conversation.tool.ConversationToolRegistry;
import com.yollo.TravelMate.domain.conversation.tool.PlaceSearchCriteriaResolver.Resolved;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchRequest;
import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationQueryParser;
import com.yollo.TravelMate.domain.place.location.LocationSearchRequest;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.Item;
import com.yollo.TravelMate.domain.place.location.LocationSearchService;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;

import lombok.RequiredArgsConstructor;

/** 추천할 후보를 찾는다. 말에 위치가 있으면 그 기준과 범위로, 없으면 앱에서 고른 필터로 찾는다. */
@Component
@RequiredArgsConstructor
public class RecommendationSearch {

    private static final PlaceSearchContext NO_FILTERS = new PlaceSearchContext(null, null, null, List.of(), null);

    private final LocationQueryParser parser;
    private final LocationSearchService locations;
    private final ConversationEvidencePreparation evidence;
    private final PlaceConversationEvidence themes;
    private final ConversationSearchPipeline pipeline;
    private final ConversationToolRegistry registry;

    /** @param location 위치로 찾지 않았으면 null */
    public record Found(
            Prepared prepared,
            LocationGuide location
    ) {}

    public Found execute(
            String userUid,
            UUID turnKey,
            ConversationRequest request,
            String query
    ) {
        LocationSearchRequest locationRequest = locationRequest(request);
        LocationQuery spoken = parser.execute(locationRequest);
        if (spoken.location().type() == LocationType.NONE) {
            return new Found(evidence.prepare(userUid, turnKey, request.withMessage(query), registry), null);
        }
        String searchText = themes.query(request.withMessage(wantedPlace(spoken, query)));
        LocationSearchResponse response = locations.search(
                new LocationQuery(searchText, spoken.location(), spoken.range(), spoken.excludePlaceNames()),
                locationRequest
        );
        return new Found(prepared(searchText, locationRequest, response), LocationGuide.of(response));
    }

    /**
     * 위치 분석은 "부모님과 갈 곳" 같은 말을 특징이 없다고 볼 때가 있다. 그대로 찾으면 조건이 사라지므로
     * 라우터가 뽑은 검색어를 쓰되, 이미 원이나 구로 적용한 기준 이름은 뺀다.
     */
    static String wantedPlace(
            LocationQuery spoken,
            String routedQuery
    ) {
        if (!spoken.semanticQuery().equals(LocationQueryParser.NO_FEATURE)) return spoken.semanticQuery();
        String wanted = Stream.of(spoken.location().name(), spoken.location().city())
                .filter(Objects::nonNull)
                .reduce(routedQuery, (query, anchor) -> query.replace(anchor, ""))
                .strip();
        return wanted.isEmpty() ? LocationQueryParser.NO_FEATURE : wanted;
    }

    private static LocationSearchRequest locationRequest(ConversationRequest request) {
        PlaceSearchContext filters = request.searchContext() == null ? NO_FILTERS : request.searchContext();
        SearchLocation sent = request.location() == null ? SearchLocation.NONE : request.location();
        return LocationSearchRequest.builder()
                .message(request.message())
                .region(filters.region())
                .city(filters.city())
                .category(filters.category())
                .excludePlaceIds(filters.excludePlaceIds())
                .currentLocation(sent.currentPoint())
                .selectedPlaceId(sent.selectedPlaceId())
                .radiusMeters(sent.radiusMeters())
                .resultCount(RecommendationEvidence.JUDGED_PLACES)
                .build();
    }

    private Prepared prepared(
            String searchText,
            LocationSearchRequest request,
            LocationSearchResponse response
    ) {
        // 검색 조건은 관측 기록과 LLM 입력에 들어가므로 원의 중심은 넣지 않는다.
        var criteria = new PlaceSearchRequest(
                searchText,
                request.region(),
                request.city(),
                request.category(),
                request.excludePlaceIds(),
                null,
                request.resultCount(),
                RankingMode.RERANKED
        );
        ConversationTool.Result found = pipeline.evidence(new SearchModule.Batch(
                new Resolved(criteria, Map.of()),
                response.results().stream().map(Item::place).toList()
        ));
        // 현재 위치에서 잰 거리를 여러 개 저장하면 좌표를 되짚을 수 있어 앱이 자기 좌표로 계산한다.
        if (response.appliedLocation() != null && response.appliedLocation().type() != LocationType.CURRENT_LOCATION) {
            for (int index = 0; index < response.results().size(); index++) {
                Item item = response.results().get(index);
                ((ObjectNode) found.publicData().get(index))
                        .put("distanceMeters", item.distanceMeters())
                        .put("walkMinutes", item.estimatedWalkMinutes());
            }
        }
        return new Prepared(response.results().isEmpty() ? State.EMPTY : State.READY, ConversationTool.Name.SEARCH_PLACES, found);
    }
}
