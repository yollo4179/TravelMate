package com.yollo.TravelMate.domain.place.source.tourapi.service;

import java.util.List;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.place.data.internal.SimilarPlace;
import com.yollo.TravelMate.domain.place.repository.PlaceCatalogRepository;
import com.yollo.TravelMate.domain.place.source.tourapi.data.TourPlaceCandidate;
import com.yollo.TravelMate.domain.place.source.tourapi.support.PlaceNameSimilarity;

import lombok.RequiredArgsConstructor;

/** TourAPI가 같은 장소를 새 contentid로 다시 등록하는 일이 있어, 저장 전에 이름과 위치가 비슷한 기존 장소를 찾는다. */
@Component
@RequiredArgsConstructor
public class TourPlaceDuplicateFinder {

    // 큰 공원은 등록할 때마다 좌표가 수백 m씩 달라진다.
    private static final int MAX_DISTANCE_METERS = 1000;

    private final PlaceCatalogRepository placeCatalogRepository;

    public List<SimilarPlace> find(TourPlaceCandidate candidate) {
        String name = candidate.item().title();
        return placeCatalogRepository.findNearby(
                        candidate.item().mapY(),
                        candidate.item().mapX(),
                        MAX_DISTANCE_METERS
                ).stream()
                // 좌표가 없는 기존 장소는 위치로 가릴 수 없으므로 이름이 같을 때만 의심한다.
                .filter(place -> place.distanceMeters() == null
                        ? PlaceNameSimilarity.isSame(name, place.name())
                        : PlaceNameSimilarity.isSimilar(name, place.name()))
                .toList();
    }
}
