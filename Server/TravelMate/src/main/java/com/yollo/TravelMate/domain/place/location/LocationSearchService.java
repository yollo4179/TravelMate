package com.yollo.TravelMate.domain.place.location;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.yollo.TravelMate.domain.conversation.pipeline.ModuleSelection;
import com.yollo.TravelMate.domain.place.client.PlaceSemanticSearchClient;
import com.yollo.TravelMate.domain.place.data.internal.AnchorPlace;
import com.yollo.TravelMate.domain.place.data.request.PlaceSearchRequest;
import com.yollo.TravelMate.domain.place.data.result.PlaceSemanticSearchResult;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.AppliedLocation;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.Expansion;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.Item;
import com.yollo.TravelMate.domain.place.repository.AnchorPlaceRepository;
import com.yollo.TravelMate.domain.place.repository.LegalDistrictRepository;
import com.yollo.TravelMate.domain.place.service.PlaceSemanticSearchService.RankingMode;
import com.yollo.TravelMate.domain.plan.data.request.PlanContext;
import com.yollo.TravelMate.domain.route.client.StraightLineWalkTimeProvider;
import com.yollo.TravelMate.domain.route.client.WalkTimeClient;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;
import com.yollo.TravelMate.domain.route.util.GeoDistance;

import lombok.RequiredArgsConstructor;

/** 말 → 조건 → 기준과 범위 → 검색 → 도보 시간 확인 순서로 가까운 장소를 찾는다. 거리는 거르는 데만 쓰고 순위에는 넣지 않는다. */
@Service
@RequiredArgsConstructor
public class LocationSearchService {

    private static final Logger log = LoggerFactory.getLogger(LocationSearchService.class);
    /** 도보 시간을 넘긴 장소 대신 다음 순위를 봐야 하므로 검색 서버의 후보를 모두 받는다. */
    private static final int WALK_CANDIDATE_COUNT = 30;
    private static final int MAX_ROUTE_CALLS = 5;
    private static final Pattern REGION_ENDING = Pattern.compile("(특별시|광역시|시)?\\s*(전체|시내|도심|안)?(에서는|에서|에|의)?$");

    private final LocationQueryParser parser;
    private final List<AnchorResolver> anchors;
    private final LocationRangePolicy ranges;
    private final AnchorPlaceRepository places;
    private final LegalDistrictRepository legalDistricts;
    private final PlaceSemanticSearchClient searchClient;
    private final WalkTimeClient walkTimes;

    public LocationSearchResponse execute(LocationSearchRequest request) {
        return search(parser.execute(request), request);
    }

    /** 이미 나눠 담은 조건으로 검색한다. LLM을 부르지 않는다. */
    public LocationSearchResponse search(
            LocationQuery query,
            LocationSearchRequest request
    ) {
        return search(query, request, null);
    }

    public LocationSearchResponse search(
            LocationQuery query,
            LocationSearchRequest request,
            String spokenQuery
    ) {
        try {
            return find(query, request, spokenQuery);
        } catch (LocationSearchStoppedException stop) {
            log.info("위치 검색 중단: type={}, status={}", query.location().type(), stop.status());
            return LocationSearchResponse.stopped(stop);
        }
    }

    /** "서울", "서울에서"처럼 추천하는 시·도 전체를 말했는지. "서울역"은 아니다. */
    public boolean isWholeRegion(String spoken) {
        return spoken != null && !legalDistricts.findCodes(REGION_ENDING.matcher(spoken.strip()).replaceFirst(""), null).isEmpty();
    }

    /** 앞에서 쓴 범위를 한 단계 넓힌 반경. 원으로 찾지 않았거나 쓸 수 없는 범위였으면 비어 있다. */
    public OptionalInt widerRadius(LocationQuery previous) {
        if (!canKeepRange(previous)) return OptionalInt.empty();
        return OptionalInt.of(ranges.wider(ranges.resolve(previous.range()).radiusMeters()));
    }

    /** 앞에서 쓴 범위를 다음 검색에서도 쓸 수 있는지. */
    public boolean canKeepRange(LocationQuery previous) {
        if (!previous.location().type().hasRadius() || previous.range().travelMode() == TravelMode.OTHER) return false;
        try {
            ranges.resolve(previous.range());
            return true;
        } catch (LocationSearchStoppedException invalidRange) {
            return false;
        }
    }

    /**
     * 검색하지 않고 범위 안의 장소만 센다. 기준 위치를 정할 수 없으면 0이다.
     *
     * @param pin 위치를 말하지 않았을 때 앱의 지도 핀으로 좁힌 범위, 없으면 null
     */
    public long count(
            LocationQuery query,
            LocationSearchRequest request,
            PlaceSearchRequest.SearchArea pin
    ) {
        try {
            SearchAnchor anchor = anchor(query.location(), request);
            boolean pinned = query.location().type() == LocationType.NONE && pin != null;
            GeoPoint center = pinned ? GeoPoint.of(pin.center().lat(), pin.center().lon()) : anchor.center();
            return places.countCandidates(
                    center,
                    pinned ? pin.radiusMeters() : center == null ? 0 : ranges.resolve(range(query, request)).countedMeters(),
                    districtCodes(request.region(), anchor.city() == null ? request.city() : anchor.city()),
                    excludedIds(query, request, anchor)
            );
        } catch (LocationSearchStoppedException stop) {
            return 0;
        }
    }

    /** 이 이름의 장소. 같은 이름이 여럿이면 모두. */
    public List<Long> named(List<String> placeNames) {
        return placeNames.stream().flatMap(name -> places.findByName(name).stream()).map(AnchorPlace::id).distinct().toList();
    }

    private LocationSearchResponse find(
            LocationQuery query,
            LocationSearchRequest request,
            String spokenQuery
    ) {
        if (query.range().travelMode() == TravelMode.OTHER) {
            throw new LocationSearchStoppedException(LocationSearchStatus.UNSUPPORTED_TRAVEL_MODE);
        }
        SearchAnchor anchor = anchor(query.location(), request);
        SearchRange range = anchor.center() == null ? null : ranges.resolve(range(query, request));
        List<Long> excluded = excludedIds(query, request, anchor);
        String city = anchor.city() == null ? request.city() : anchor.city();
        List<String> districtCodes = districtCodes(request.region(), city);
        List<Item> results = results(query.semanticQuery(), request, city, anchor, range, excluded, spokenQuery);
        long candidateCount = places.countCandidates(
                anchor.center(),
                range == null ? 0 : range.countedMeters(),
                districtCodes,
                excluded
        );
        log.info("위치 검색: type={}, radiusMeters={}, results={}", anchor.type(), range == null ? null : range.radiusMeters(), results.size());
        return new LocationSearchResponse(
                results.isEmpty() ? LocationSearchStatus.NO_RESULTS : LocationSearchStatus.OK,
                new AppliedLocation(
                        anchor.type(),
                        anchor.label(),
                        range == null ? null : range.radiusMeters(),
                        range == null ? null : range.walkMinutes()
                ),
                candidateCount,
                results,
                List.of(),
                range == null ? null : expansion(anchor, range, districtCodes, excluded),
                anchor.kakaoAnchor()
        );
    }

    private static LocationQuery.Range range(
            LocationQuery query,
            LocationSearchRequest request
    ) {
        return request.radiusMeters() == null
                ? query.range()
                : new LocationQuery.Range(request.radiusMeters(), null, query.range().travelMode(), null);
    }

    private SearchAnchor anchor(
            LocationQuery.Location location,
            LocationSearchRequest request
    ) {
        // "여기"는 앱에서 고른 장소가 없으면 지금 있는 곳이다.
        LocationType type = location.type() == LocationType.SELECTED_PLACE && request.selectedPlaceId() == null
                ? LocationType.CURRENT_LOCATION
                : location.type();
        return ModuleSelection.requireOne(anchors, candidate -> candidate.supports(type), "location anchor").execute(location, request);
    }

    private List<String> districtCodes(
            String region,
            String city
    ) {
        if (region == null && city == null) return List.of();
        List<String> codes = legalDistricts.findCodes(region, city);
        if (codes.isEmpty()) throw new LocationSearchStoppedException(LocationSearchStatus.PLACE_NOT_FOUND);
        return codes;
    }

    /** 기준 장소 자신과, 앱에서 이미 뺀 장소와, 빼 달라고 한 이름의 장소. 같은 이름이 여럿이면 모두 뺀다. */
    private List<Long> excludedIds(
            LocationQuery query,
            LocationSearchRequest request,
            SearchAnchor anchor
    ) {
        return Stream.concat(
                Stream.concat(Stream.ofNullable(anchor.placeId()), request.excludePlaceIds().stream()),
                named(query.excludePlaceNames()).stream()
        ).distinct().toList();
    }

    private List<Item> results(
            String semanticQuery,
            LocationSearchRequest request,
            String city,
            SearchAnchor anchor,
            SearchRange range,
            List<Long> excluded,
            String spokenQuery
    ) {
        boolean limitedByWalk = range != null && range.walkMinutes() != null;
        int limit = limitedByWalk ? WALK_CANDIDATE_COUNT : request.resultCount();
        var area = range == null ? null : circle(anchor.center(), range.radiusMeters());
        List<PlaceSemanticSearchResult> ranked = spokenQuery == null
                ? searchClient.search(
                        semanticQuery,
                        request.region(),
                        city,
                        request.category(),
                        limit,
                        area,
                        RankingMode.RERANKED,
                        excluded
                )
                : searchClient.search(
                        semanticQuery,
                        request.region(),
                        city,
                        request.category(),
                        limit,
                        area,
                        RankingMode.RERANKED,
                        excluded,
                        spokenQuery
                );
        if (limitedByWalk) return withinWalk(ranked, anchor, range.walkMinutes(), request.resultCount());
        return ranked.stream().map(place -> item(place, anchor.center())).toList();
    }

    /** 순위대로 도보 시간을 확인해 넘으면 다음 장소로 넘어간다. 길찾기를 다섯 번 쓴 뒤에는 추정값으로 본다. */
    private List<Item> withinWalk(
            List<PlaceSemanticSearchResult> ranked,
            SearchAnchor anchor,
            int maxMinutes,
            int resultCount
    ) {
        GeoPoint center = anchor.center();
        // 카카오 길찾기는 좌표를 URL로만 받는다. 사용자의 현재 좌표는 URL에 싣지 않으므로 추정 시간으로 거른다.
        int maxRouteCalls = anchor.type() == LocationType.CURRENT_LOCATION ? 0 : MAX_ROUTE_CALLS;
        List<Item> accepted = new ArrayList<>();
        int routeCalls = 0;
        for (PlaceSemanticSearchResult place : ranked) {
            if (accepted.size() == resultCount) break;
            Item estimated = item(place, center);
            OptionalInt minutes = routeCalls++ < maxRouteCalls
                    ? routeMinutes(center, place, estimated.estimatedWalkMinutes())
                    : OptionalInt.of(estimated.estimatedWalkMinutes());
            if (minutes.isPresent() && minutes.getAsInt() <= maxMinutes) {
                accepted.add(new Item(place, estimated.distanceMeters(), minutes.getAsInt()));
            }
        }
        return List.copyOf(accepted);
    }

    /** 비어 있으면 걸어갈 길이 없는 곳이다. 길찾기 자체가 실패하면 추정값을 쓴다. */
    private OptionalInt routeMinutes(
            GeoPoint center,
            PlaceSemanticSearchResult place,
            int estimatedMinutes
    ) {
        try {
            return walkTimes.fetchMinutes(center, GeoPoint.of(place.place().latitude(), place.place().longitude()));
        } catch (RuntimeException exception) {
            // 예외 메시지에 요청 좌표가 들어 있을 수 있어 종류만 남긴다.
            log.warn("도보 시간 조회 실패, 추정값 사용: {}", exception.getClass().getSimpleName());
            return OptionalInt.of(estimatedMinutes);
        }
    }

    private Expansion expansion(
            SearchAnchor anchor,
            SearchRange range,
            List<String> districtCodes,
            List<Long> excluded
    ) {
        OptionalInt wider = ranges.nextStep(range.radiusMeters());
        if (wider.isEmpty()) return null;
        return new Expansion(
                wider.getAsInt(),
                places.countCandidates(anchor.center(), wider.getAsInt(), districtCodes, excluded)
        );
    }

    private static Item item(
            PlaceSemanticSearchResult place,
            GeoPoint center
    ) {
        if (center == null) return new Item(place, null, null);
        double meters = GeoDistance.meters(
                center.latitude(),
                center.longitude(),
                place.place().latitude(),
                place.place().longitude()
        );
        return new Item(place, (int) Math.round(meters), StraightLineWalkTimeProvider.estimateMinutes(meters));
    }

    private static PlanContext.Area circle(
            GeoPoint center,
            int radiusMeters
    ) {
        return new PlanContext.Area(
                PlanContext.AreaType.CIRCLE,
                new PlanContext.Coordinate(center.latitude(), center.longitude()),
                radiusMeters,
                null
        );
    }
}
