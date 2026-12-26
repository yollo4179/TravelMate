package com.yollo.TravelMate.domain.place.location;

import com.yollo.TravelMate.domain.route.client.StraightLineWalkTimeProvider;

/**
 * 코드가 정한 범위.
 *
 * @param radiusMeters 검색 DB에서 먼저 거르는 반경
 * @param walkMinutes 최대 도보 시간, 거리로 말했으면 null
 */
public record SearchRange(
        int radiusMeters,
        Integer walkMinutes
) {
    /** 범위 안 장소 수를 셀 때 쓰는 반경. 도보 조건은 우회를 더한 추정 시간으로 센다. */
    double countedMeters() {
        return walkMinutes == null
                ? radiusMeters
                : Math.min(radiusMeters, StraightLineWalkTimeProvider.reachableMeters(walkMinutes));
    }
}
