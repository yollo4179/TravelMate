package com.yollo.TravelMate.domain.place.location;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.place.client.PlaceSearchTransport;

@Component
class CurrentLocationResolver implements AnchorResolver {

    private static final String LABEL = "현재 위치";

    private final PlaceSearchTransport.Kind transport;

    CurrentLocationResolver(@Value("${travelmate.search.transport:KAFKA}") PlaceSearchTransport.Kind transport) {
        this.transport = transport;
    }

    @Override
    public boolean supports(LocationType type) {
        return type == LocationType.CURRENT_LOCATION;
    }

    @Override
    public SearchAnchor execute(
            LocationQuery.Location location,
            LocationSearchRequest request
    ) {
        if (request.currentLocation() == null) throw new LocationSearchStoppedException(LocationSearchStatus.NEED_LOCATION);
        // Kafka 방식은 요청을 DB와 토픽에 저장하므로 현재 좌표가 남는다.
        if (transport == PlaceSearchTransport.Kind.KAFKA) {
            throw new IllegalStateException("현재 위치 검색은 travelmate.search.transport=GRPC에서만 쓸 수 있습니다.");
        }
        return new SearchAnchor(LocationType.CURRENT_LOCATION, LABEL, request.currentLocation(), null, null);
    }
}
