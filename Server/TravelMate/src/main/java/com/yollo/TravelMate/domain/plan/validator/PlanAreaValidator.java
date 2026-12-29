package com.yollo.TravelMate.domain.plan.validator;

import com.yollo.TravelMate.domain.place.data.result.PlaceResult;
import com.yollo.TravelMate.domain.plan.data.request.PlanContext;
import com.yollo.TravelMate.domain.route.util.GeoDistance;

public final class PlanAreaValidator {
    private PlanAreaValidator() {}

    public static boolean contains(PlanContext.Area area, PlaceResult place) {
        return distanceMeters(area.center(), place) <= area.radiusMeters();
    }

    private static double distanceMeters(PlanContext.Coordinate center, PlaceResult place) {
        if (place.latitude() == null || place.longitude() == null
                || !Double.isFinite(place.latitude()) || !Double.isFinite(place.longitude())
                || Math.abs(place.latitude()) > 90 || Math.abs(place.longitude()) > 180) {
            return Double.POSITIVE_INFINITY;
        }
        return GeoDistance.meters(center.lat(), center.lon(), place.latitude(), place.longitude());
    }
}
