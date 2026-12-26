package com.yollo.TravelMate.domain.place.location;

import java.util.List;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.place.data.internal.AnchorPlace;
import com.yollo.TravelMate.domain.place.data.internal.LegalDistrict;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.PlaceChoice;
import com.yollo.TravelMate.domain.place.repository.AnchorPlaceRepository;

import lombok.RequiredArgsConstructor;

/** 정확한 이름과 별칭으로만 찾는다. 비슷한 이름이나 가까운 곳으로 대신하지 않는다. */
@Component
@RequiredArgsConstructor
class NamedPlaceResolver implements AnchorResolver {

    private final AnchorPlaceRepository places;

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
        if (matches.isEmpty()) throw new LocationSearchStoppedException(LocationSearchStatus.PLACE_NOT_FOUND);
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
}
