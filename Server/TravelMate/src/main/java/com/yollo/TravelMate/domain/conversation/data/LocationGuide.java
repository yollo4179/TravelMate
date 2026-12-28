package com.yollo.TravelMate.domain.conversation.data;

import java.text.DecimalFormat;
import java.util.List;

import com.yollo.TravelMate.domain.place.data.result.PlaceCoverage;
import com.yollo.TravelMate.domain.place.location.KakaoAnchor;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.AppliedLocation;
import com.yollo.TravelMate.domain.place.location.LocationSearchResponse.PlaceChoice;
import com.yollo.TravelMate.domain.place.location.LocationSearchStatus;
import com.yollo.TravelMate.domain.place.location.LocationType;

/**
 * 위치로 찾은 결과를 앱이 어떻게 이어 갈지 알려 준다.
 *
 * @param applied 실제로 적용한 기준과 범위. 검색하지 않고 끝나면 null
 * @param choices 같은 이름이 여럿일 때 고를 장소
 * @param kakaoAnchor 기준 위치를 카카오에서 찾았을 때만 있다. 거리와 후보는 앱이 결과를 읽을 때 다시 찾아 채운다
 * @param widerRadiusMeters 장소가 부족할 때 제안하는 반경. 사용자가 고르기 전에는 넓히지 않는다
 */
public record LocationGuide(
        LocationSearchStatus status,
        AppliedLocation applied,
        List<PlaceChoice> choices,
        Integer widerRadiusMeters,
        KakaoAnchor kakaoAnchor
) {

    public LocationGuide {
        choices = List.copyOf(choices);
    }

    public static LocationGuide of(LocationSearchResponse response) {
        var wider = response.suggestedExpansion();
        // 넓혀도 장소가 늘지 않으면 제안하지 않는다.
        boolean useful = wider != null && wider.candidateCount() > response.candidateCount();
        return new LocationGuide(
                response.status(),
                response.appliedLocation(),
                response.ambiguousPlaces(),
                useful ? wider.radiusMeters() : null,
                response.kakaoAnchor()
        );
    }

    /** 넓히기를 묻지 않을 때. */
    public LocationGuide withoutWider() {
        return withWider(null);
    }

    public LocationGuide withWider(Integer radiusMeters) {
        return new LocationGuide(status, applied, choices, radiusMeters, kakaoAnchor);
    }

    /** 적용한 범위를 사용자에게 말하는 방식. 예: "1.5km", "걸어서 10분", "종로구". */
    public String range() {
        if (applied.type() == LocationType.ADMIN_AREA) return PlaceCoverage.District.label(applied.label());
        return applied.walkMinutes() == null ? distance(applied.radiusMeters()) : "걸어서 %d분".formatted(applied.walkMinutes());
    }

    public String widerRange() {
        return distance(widerRadiusMeters);
    }

    private static String distance(int meters) {
        return meters < 1000 ? meters + "m" : new DecimalFormat("0.#").format(meters / 1000.0) + "km";
    }

    public boolean hasPlaces() {
        return status == LocationSearchStatus.OK;
    }
}
