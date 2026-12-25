package com.yollo.TravelMate.domain.route.data.internal;

import com.yollo.TravelMate.domain.route.exception.RouteErrorCode;
import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;

/**
 * WGS84 좌표. places 테이블의 latitude/longitude를 그대로 받는다.
 * 카카오 길찾기는 X=경도, Y=위도이므로 순서를 바꿔 쓰는 실수를 막으려고 이름 있는 필드로 둔다.
 */
public record GeoPoint(
        double latitude,
        double longitude,
        String name) {

    public GeoPoint {
        // 범위 안을 묻는 형태로 써야 NaN도 걸러진다(NaN과의 비교는 모두 false). API 좌표 검증은 여기 한곳에서만 한다.
        if (!(latitude >= -90 && latitude <= 90 && longitude >= -180 && longitude <= 180)) {
            throw new ErrorCodeException(RouteErrorCode.INVALID_REQUEST);
        }
    }

    public static GeoPoint of(
            double latitude,
            double longitude) {
        return new GeoPoint(latitude, longitude, null);
    }
}
