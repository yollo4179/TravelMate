package com.yollo.TravelMate.domain.route.util;

/** 두 좌표 사이의 직선거리(지구를 구로 본 하버사인). DB의 PostGIS 거리와 최대 0.3% 차이가 난다. */
public final class GeoDistance {

    private static final double EARTH_RADIUS_METERS = 6_371_000;

    private GeoDistance() {}

    public static double meters(
            double latitude,
            double longitude,
            double otherLatitude,
            double otherLongitude) {
        double haversine = Math.pow(Math.sin(Math.toRadians(otherLatitude - latitude) / 2), 2)
                + Math.cos(Math.toRadians(latitude)) * Math.cos(Math.toRadians(otherLatitude))
                * Math.pow(Math.sin(Math.toRadians(otherLongitude - longitude) / 2), 2);
        return EARTH_RADIUS_METERS * 2 * Math.asin(Math.sqrt(Math.min(1, haversine)));
    }
}
