package com.yollo.TravelMate.domain.route.client;

import java.util.OptionalInt;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;
import com.yollo.TravelMate.domain.route.util.GeoDistance;

/**
 * 직선거리로 도보 시간을 추정한다. 외부 호출이 없어 평가와 카카오 장애 때 쓴다.
 * 강이나 철길처럼 돌아가야 하는 곳은 실제보다 짧게 나온다.
 */
@Component
public class StraightLineWalkTimeProvider implements WalkTimeProvider {

    /** 길은 직선보다 길어서 곱하는 값. */
    private static final double DETOUR_FACTOR = 1.3;
    /** 시속 약 4km. */
    public static final int METERS_PER_MINUTE = 67;

    @Override
    public boolean supports(Kind kind) {
        return kind == Kind.STRAIGHT_LINE;
    }

    @Override
    public OptionalInt execute(
            GeoPoint origin,
            GeoPoint destination) {
        return OptionalInt.of(estimateMinutes(GeoDistance.meters(
                origin.latitude(),
                origin.longitude(),
                destination.latitude(),
                destination.longitude())));
    }

    /** 직선거리에 우회를 더해 추정한 도보 시간(분, 올림). */
    public static int estimateMinutes(double meters) {
        return (int) Math.ceil(meters * DETOUR_FACTOR / METERS_PER_MINUTE);
    }

    /** 추정 도보 시간이 minutes를 넘지 않는 가장 먼 직선거리(m). */
    public static double reachableMeters(int minutes) {
        return minutes * METERS_PER_MINUTE / DETOUR_FACTOR;
    }
}
