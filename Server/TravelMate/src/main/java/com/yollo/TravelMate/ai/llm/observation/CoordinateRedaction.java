package com.yollo.TravelMate.ai.llm.observation;

import java.util.regex.Pattern;

/**
 * 기록에 남길 JSON에서 {lat, lon} 좌표를 지운다. 일정의 출발지, 도착지, 지도 핀이 이 모양이고, 장소의 좌표는 latitude/longitude라 남는다.
 * 같은 요청이 문자열로 한 번 더 감싸여 기록되기도 해서, 따옴표 앞 역슬래시 수와 관계없이 찾는다.
 */
public final class CoordinateRedaction {
    private static final Pattern COORDINATE = Pattern.compile("\\{[^{}]*?(\\\\*)\"(?:lat|lon)\\1\"[^{}:]*:[^{}]*}");

    private CoordinateRedaction() {}

    public static String execute(String json) {
        return COORDINATE.matcher(json).replaceAll("$1\"REDACTED$1\"");
    }
}
