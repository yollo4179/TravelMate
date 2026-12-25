package com.yollo.TravelMate.domain.route.util;

import java.util.Arrays;
import java.util.List;

/** 카카오 길찾기 응답 값을 내부 표현으로 바꾸는 상태 없는 변환 함수 모음. */
public final class RouteValues {

    private static final int SECONDS_PER_MINUTE = 60;

    private RouteValues() {}

    /** 일정에 "몇 분"으로 보여 줄 때 덜 걸린다고 말하지 않도록 올림한다. 59초는 1분이다. */
    public static int ceilMinutes(int seconds) {
        return (seconds + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE;
    }

    public static int orZero(Integer value) {
        return value == null ? 0 : value;
    }

    public static <T> List<T> orEmpty(List<T> values) {
        return values == null ? List.of() : values;
    }

    /** 카카오가 새 Enum 값을 추가해도 응답 파싱이 깨지지 않게 모르는 값은 fallback으로 둔다. */
    public static <E extends Enum<E>> E parseEnum(
            Class<E> type,
            String value,
            E fallback) {
        return Arrays.stream(type.getEnumConstants())
                .filter(constant -> constant.name().equals(value))
                .findFirst()
                .orElse(fallback);
    }
}
