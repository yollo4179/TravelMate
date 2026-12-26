package com.yollo.TravelMate.domain.place.location;

import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.place.client.PlaceSearchTransport;
import com.yollo.TravelMate.domain.place.data.internal.AnchorPlace;
import com.yollo.TravelMate.domain.place.data.internal.LegalDistrict;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.PlaceChoice;
import com.yollo.TravelMate.domain.place.repository.AnchorPlaceRepository;

/** 우리 장소 DB의 이름과 별칭에서 먼저 찾고, 없으면 카카오에서 찾는다. 비슷한 이름이나 가까운 곳으로 대신하지 않는다. */
@Component
class NamedPlaceResolver implements AnchorResolver {

    private static final Logger log = LoggerFactory.getLogger(NamedPlaceResolver.class);

    private final AnchorPlaceRepository places;
    private final KakaoAnchorFinder kakao;
    private final PlaceSearchTransport.Kind transport;

    NamedPlaceResolver(
            AnchorPlaceRepository places,
            KakaoAnchorFinder kakao,
            @Value("${travelmate.search.transport:KAFKA}") PlaceSearchTransport.Kind transport
    ) {
        this.places = places;
        this.kakao = kakao;
        this.transport = transport;
    }

    @Override
    public boolean supports(LocationType type) {
        return type == LocationType.NAMED_PLACE;
    }

    @Override
    public SearchAnchor execute(
            LocationQuery.Location location,
            LocationSearchRequest request
    ) {
        List<AnchorPlace> matches = places.findByName(location.name());
        if (matches.isEmpty()) return fromKakao(location, request);
        List<AnchorPlace> inCity = matches.size() == 1 || location.city() == null
                ? matches
                : matches.stream().filter(place -> LegalDistrict.shortDistrictName(location.city()).equals(place.city())).toList();
        if (inCity.size() == 1) return SearchAnchor.of(LocationType.NAMED_PLACE, inCity.get(0));
        // 같은 이름 가운데 사용자가 앱에서 고른 곳이 있으면 그곳이다.
        var chosen = matches.stream().filter(place -> Long.valueOf(place.id()).equals(request.selectedPlaceId())).findFirst();
        if (chosen.isPresent()) return SearchAnchor.of(LocationType.NAMED_PLACE, chosen.get());
        throw new LocationSearchStoppedException(
                LocationSearchStatus.AMBIGUOUS_PLACE,
                matches.stream().map(place -> new PlaceChoice(place.id(), place.name(), place.city())).toList()
        );
    }

    private SearchAnchor fromKakao(
            LocationQuery.Location location,
            LocationSearchRequest request
    ) {
        // Kafka 방식은 검색 요청을 DB와 토픽에 저장하므로 카카오 좌표가 남는다.
        if (transport == PlaceSearchTransport.Kind.KAFKA) {
            log.warn("카카오 기준 위치는 travelmate.search.transport=GRPC에서만 쓸 수 있습니다.");
            throw new LocationSearchStoppedException(LocationSearchStatus.LOCATION_LOOKUP_FAILED);
        }
        var found = kakao.find(location.name(), location.city());
        var chosen = found.exact() && found.places().size() == 1
                ? Optional.of(found.places().get(0))
                : found.places().stream().filter(place -> place.id().equals(request.kakaoPlaceId())).findFirst();
        if (chosen.isEmpty()) throw new LocationSearchStoppedException(new KakaoAnchor(location.name(), location.city(), null));
        return new SearchAnchor(
                LocationType.NAMED_PLACE,
                location.name(),
                chosen.get().center(),
                null,
                null,
                new KakaoAnchor(location.name(), location.city(), chosen.get().id())
        );
    }
}
