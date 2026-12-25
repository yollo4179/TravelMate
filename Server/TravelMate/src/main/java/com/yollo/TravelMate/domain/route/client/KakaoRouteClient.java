package com.yollo.TravelMate.domain.route.client;

import java.util.OptionalInt;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.route.data.request.RouteRequestDto;
import com.yollo.TravelMate.domain.route.data.response.KakaoTransportRouteResponseDto;
import com.yollo.TravelMate.domain.route.data.response.KakaoWalkwayRouteResponseDto;
import com.yollo.TravelMate.domain.route.service.KakaoTransportService;
import com.yollo.TravelMate.domain.route.service.KakaoWalkwayService;

import lombok.RequiredArgsConstructor;

/**
 * 카카오 길찾기 진입점. 도보와 대중교통 기능을 각 서비스에 맡기고(합성) 이 클래스는 위임만 한다.
 * 플랜·툴 등 외부 코드는 이 클라이언트 하나만 주입받아 쓴다.
 */
@Component
@RequiredArgsConstructor
public class KakaoRouteClient {

    private final KakaoWalkwayService kakaoWalkwayService;
    private final KakaoTransportService kakaoTransportService;

    /** 도보 소요 시간(분). 경로가 없으면 비어 있다. */
    public OptionalInt fetchWalkwayMinutes(RouteRequestDto request) {
        return kakaoWalkwayService.fetchDurationMinutes(request);
    }

    /** 도보 경로 결과 스키마. */
    public KakaoWalkwayRouteResponseDto fetchWalkwayRoute(RouteRequestDto request) {
        return kakaoWalkwayService.fetchRoute(request);
    }

    /** 가장 빠른 대중교통 경로의 소요 시간(분). 경로가 없으면 비어 있다. */
    public OptionalInt fetchTransportMinutes(RouteRequestDto request) {
        return kakaoTransportService.fetchDurationMinutes(request);
    }

    /** 대중교통 경로 결과 스키마(후보 경로 전체). */
    public KakaoTransportRouteResponseDto fetchTransportRoute(RouteRequestDto request) {
        return kakaoTransportService.fetchRoute(request);
    }
}
