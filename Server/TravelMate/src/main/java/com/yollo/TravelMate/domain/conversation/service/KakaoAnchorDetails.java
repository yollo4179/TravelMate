package com.yollo.TravelMate.domain.conversation.service;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yollo.TravelMate.domain.place.location.KakaoAnchor;
import com.yollo.TravelMate.domain.place.location.KakaoAnchorFinder;
import com.yollo.TravelMate.domain.route.client.StraightLineWalkTimeProvider;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;
import com.yollo.TravelMate.domain.route.util.GeoDistance;

import lombok.RequiredArgsConstructor;

/**
 * 카카오에서 찾은 기준 위치의 거리와 후보 이름은 저장하지 않는다. 앱이 끝난 결과를 읽을 때 카카오를 다시 불러 응답에만 채운다.
 * 카카오가 응답하지 않으면 채우지 않고 저장된 그대로 돌려준다.
 */
@Component
@RequiredArgsConstructor
public class KakaoAnchorDetails {

    private final KakaoAnchorFinder finder;
    private final ObjectMapper mapper;

    public JsonNode fill(JsonNode result) {
        if (result == null || !(result.path("location") instanceof ObjectNode location) || !location.path("kakaoAnchor").isObject()) return result;
        var anchor = mapper.convertValue(location.get("kakaoAnchor"), KakaoAnchor.class);
        if (anchor.placeId() == null) {
            location.set("choices", mapper.valueToTree(finder.choices(anchor)));
            return result;
        }
        // 도보 시간으로 거른 결과는 실제 경로의 시간을 봤으므로 직선거리로 추정한 시간을 붙이지 않는다.
        boolean limitedByWalk = location.path("applied").path("walkMinutes").isNumber();
        finder.center(anchor).ifPresent(center -> {
            result.path("items").forEach(card -> measure((ObjectNode) card, center, limitedByWalk));
            if (result.path("data").isArray()) result.path("data").forEach(card -> measure((ObjectNode) card, center, limitedByWalk));
            result.path("partlyConfirmed").path("items").forEach(card -> measure((ObjectNode) card, center, limitedByWalk));
            result.path("unconfirmed").path("items").forEach(card -> measure((ObjectNode) card, center, limitedByWalk));
        });
        return result;
    }

    private static void measure(
            ObjectNode card,
            GeoPoint center,
            boolean limitedByWalk
    ) {
        double meters = GeoDistance.meters(
                center.latitude(),
                center.longitude(),
                card.path("latitude").asDouble(),
                card.path("longitude").asDouble()
        );
        card.put("distanceMeters", (int) Math.round(meters));
        if (!limitedByWalk) card.put("walkMinutes", StraightLineWalkTimeProvider.estimateMinutes(meters));
    }
}
