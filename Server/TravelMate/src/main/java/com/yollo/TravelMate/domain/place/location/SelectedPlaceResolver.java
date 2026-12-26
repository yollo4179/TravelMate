package com.yollo.TravelMate.domain.place.location;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.place.repository.AnchorPlaceRepository;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
class SelectedPlaceResolver implements AnchorResolver {

    private final AnchorPlaceRepository places;

    @Override
    public boolean supports(LocationType type) {
        return type == LocationType.SELECTED_PLACE;
    }

    @Override
    public SearchAnchor execute(
            LocationQuery.Location location,
            LocationSearchRequest request
    ) {
        return places.findById(request.selectedPlaceId())
                .map(place -> SearchAnchor.of(LocationType.SELECTED_PLACE, place))
                .orElseThrow(() -> new LocationSearchStoppedException(LocationSearchStatus.PLACE_NOT_FOUND));
    }
}
