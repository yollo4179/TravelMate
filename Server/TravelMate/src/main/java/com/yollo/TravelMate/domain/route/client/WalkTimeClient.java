package com.yollo.TravelMate.domain.route.client;

import java.util.List;
import java.util.OptionalInt;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.conversation.pipeline.ModuleSelection;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;

/** 도보 시간 조회 입구. 설정에 맞는 방식 하나를 시작할 때 골라, 호출하는 쪽은 방식을 모른다. */
@Component
public class WalkTimeClient {

    private final WalkTimeProvider provider;

    public WalkTimeClient(
            List<WalkTimeProvider> providers,
            @Value("${travelmate.route.walk-time-provider:KAKAO}") WalkTimeProvider.Kind kind) {
        this.provider = ModuleSelection.requireOne(providers, candidate -> candidate.supports(kind), "walk time provider");
    }

    public OptionalInt fetchMinutes(
            GeoPoint origin,
            GeoPoint destination) {
        return provider.execute(origin, destination);
    }
}
