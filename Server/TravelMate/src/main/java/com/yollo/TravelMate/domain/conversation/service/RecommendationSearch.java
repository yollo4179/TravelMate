package com.yollo.TravelMate.domain.conversation.service;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.domain.conversation.data.ConversationRequest;
import com.yollo.TravelMate.domain.conversation.data.ConversationResponse.ResultType;
import com.yollo.TravelMate.domain.conversation.data.LocationGuide;
import com.yollo.TravelMate.domain.conversation.data.SearchLocation;
import com.yollo.TravelMate.domain.conversation.pipeline.ConversationSearchPipeline;
import com.yollo.TravelMate.domain.conversation.pipeline.SearchModule;
import com.yollo.TravelMate.domain.conversation.service.ConversationEvidencePreparation.Prepared;
import com.yollo.TravelMate.domain.conversation.service.ConversationEvidencePreparation.State;
import com.yollo.TravelMate.domain.conversation.tool.ConversationTool;
import com.yollo.TravelMate.domain.conversation.tool.ConversationToolRegistry;
import com.yollo.TravelMate.domain.conversation.tool.PlaceSearchCriteriaResolver.Resolved;
import com.yollo.TravelMate.domain.place.data.internal.PlaceCard;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchContext;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchRequest;
import com.yollo.TravelMate.domain.place.location.LocationQuery;
import com.yollo.TravelMate.domain.place.location.LocationQueryParser;
import com.yollo.TravelMate.domain.place.location.LocationSearchRequest;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.Item;
import com.yollo.TravelMate.domain.place.location.LocationSearchService;
import com.yollo.TravelMate.domain.place.location.LocationType;
import com.yollo.TravelMate.domain.place.repository.PlaceCardRepository;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;

import lombok.RequiredArgsConstructor;

/** 추천할 후보를 찾는다. 말에 위치가 있으면 그 기준과 범위로, 없으면 앱에서 고른 필터로 찾는다. */
@Component
@RequiredArgsConstructor
public class RecommendationSearch {

    private static final PlaceSearchContext NO_FILTERS = new PlaceSearchContext(null, null, null, List.of(), null);
    private static final Pattern STATION_NAME = Pattern.compile("[가-힣A-Za-z0-9]{1,20}역");

    private final LocationQueryParser parser;
    private final LocationSearchService locations;
    private final ConversationEvidencePreparation evidence;
    private final PlaceConversationEvidence themes;
    private final ConversationSearchPipeline pipeline;
    private final ConversationToolRegistry registry;
    private final PlaceCardRepository cards;
    private final ObjectMapper mapper;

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
        LocationQuery spoken = spoken(request, locationRequest, query);
        if (spoken.location().type() == LocationType.NONE) {
            Prepared prepared = evidence.prepare(userUid, turnKey, request.withMessage(query), registry);
            return new Found(withCardDetails(prepared), null);
        }
        String searchText = themes.query(request.withMessage(wantedPlace(spoken, query)));
        LocationSearchResponse response = locations.search(
                new LocationQuery(searchText, spoken.location(), spoken.range(), spoken.excludePlaceNames()),
                locationRequest
        );
        return new Found(withCardDetails(prepared(searchText, locationRequest, response)), LocationGuide.of(response));
    }

    /**
     * 위치를 묻는 말에 "서울역"이라고만 답하면 위치 분석은 앞 대화를 몰라 위치가 없다고 본다. 그러면 전체 지역을 찾게 되므로
     * 라우터가 앞 대화를 이어 만든 검색어에서 한 번 더 찾는다. "서울에서"처럼 시·도 전체를 말했으면 위치 없이 찾는 것이 맞다.
     */
    private LocationQuery spoken(
            ConversationRequest request,
            LocationSearchRequest locationRequest,
            String query
    ) {
        String message = request.message().strip();
        LocationQuery spoken = withoutWholeRegion(parser.execute(locationRequest));
        if (spoken.location().type() != LocationType.NONE || request.history().isEmpty()
                || Arrays.stream(message.split("\\s+")).anyMatch(locations::isWholeRegion)) return spoken;
        LocationQuery inContext = withoutWholeRegion(parser.execute(locationRequest.toBuilder().message(query).build()));
        // 역 이름 하나만 말한 답은 LLM이 두 번 다 놓쳐도 위치로 본다.
        boolean stationOnly = inContext.location().type() == LocationType.NONE && STATION_NAME.matcher(message).matches();
        return stationOnly ? at(inContext, new LocationQuery.Location(LocationType.NAMED_PLACE, message, null)) : inContext;
    }

    private LocationQuery withoutWholeRegion(LocationQuery spoken) {
        var location = spoken.location();
        boolean wholeRegion = location.type() == LocationType.NAMED_PLACE && locations.isWholeRegion(location.name())
                || location.type() == LocationType.ADMIN_AREA && locations.isWholeRegion(location.city());
        return wholeRegion ? at(spoken, new LocationQuery.Location(LocationType.NONE, null, null)) : spoken;
    }

    private static LocationQuery at(
            LocationQuery spoken,
            LocationQuery.Location location
    ) {
        return new LocationQuery(spoken.semanticQuery(), location, spoken.range(), spoken.excludePlaceNames());
    }

    /** 카드에 보일 원본 소개와 방문 조건을 붙인다. LLM에 주는 modelData는 바꾸지 않는다. */
    private Prepared withCardDetails(Prepared prepared) {
        if (prepared.result() == null || prepared.result().type() != ResultType.PLACES) return prepared;
        List<ObjectNode> shown = StreamSupport.stream(prepared.result().publicData().spliterator(), false).map(ObjectNode.class::cast).toList();
        Map<Long, PlaceCard> details = cards.findByIds(shown.stream().map(card -> card.path("placeId").asLong()).toList());
        shown.stream().filter(card -> details.containsKey(card.path("placeId").asLong())).forEach(card -> {
            PlaceCard detail = details.get(card.path("placeId").asLong());
            card.put("description", detail.introduction()).set("visitCondition", mapper.valueToTree(detail.visitCondition()));
        });
        return prepared;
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
                .kakaoPlaceId(sent.kakaoPlaceId())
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
        // 카카오 좌표도 마찬가지라 KakaoAnchorDetails가 결과를 읽을 때 채운다.
        if (response.appliedLocation() != null && response.appliedLocation().type() != LocationType.CURRENT_LOCATION && response.kakaoAnchor() == null) {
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
