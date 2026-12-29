package com.yollo.TravelMate.domain.route.client;

import java.util.OptionalInt;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;
import com.yollo.TravelMate.domain.route.data.request.RouteRequestDto;
import com.yollo.TravelMate.domain.route.service.KakaoWalkwayService;

import lombok.RequiredArgsConstructor;

/** 카카오 도보 길찾기로 실제 경로의 시간을 구한다. 호출마다 카카오 사용량을 쓴다. */
@Component
@RequiredArgsConstructor
public class KakaoWalkTimeProvider implements WalkTimeProvider {

    private final KakaoWalkwayService kakaoWalkwayService;

    @Override
    public boolean supports(Kind kind) {
        return kind == Kind.KAKAO;
    }

    @Override
    public OptionalInt execute(
            GeoPoint origin,
            GeoPoint destination) {
        return kakaoWalkwayService.fetchDurationMinutes(RouteRequestDto.builder()
                .origin(origin)
                .destination(destination)
                .build());
    }
}
