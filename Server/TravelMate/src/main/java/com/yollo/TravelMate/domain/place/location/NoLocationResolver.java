package com.yollo.TravelMate.domain.place.location;

import org.springframework.stereotype.Component;

@Component
class NoLocationResolver implements AnchorResolver {

    @Override
    public boolean supports(LocationType type) {
        return type == LocationType.NONE;
    }

    @Override
    public SearchAnchor execute(
            LocationQuery.Location location,
            LocationSearchRequest request
    ) {
        return new SearchAnchor(LocationType.NONE, null, null, null, null);
    }
}
