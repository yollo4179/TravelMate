package com.yollo.TravelMate.domain.place.location;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.place.data.internal.LegalDistrict;

/** 구 이름은 원으로 바꾸지 않고 기존 구 필터로 거른다. */
@Component
class AdminAreaResolver implements AnchorResolver {

    @Override
    public boolean supports(LocationType type) {
        return type == LocationType.ADMIN_AREA;
    }

    @Override
    public SearchAnchor execute(
            LocationQuery.Location location,
            LocationSearchRequest request
    ) {
        String city = LegalDistrict.shortDistrictName(location.city());
        return new SearchAnchor(LocationType.ADMIN_AREA, city, null, city, null);
    }
}
