package com.yollo.TravelMate.domain.route.controller;

import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.yollo.TravelMate.domain.route.client.KakaoRouteClient;
import com.yollo.TravelMate.domain.route.data.enums.WalkwayRoutePreference;
import com.yollo.TravelMate.domain.route.data.internal.GeoPoint;
import com.yollo.TravelMate.domain.route.data.request.RouteRequestDto;
import com.yollo.TravelMate.domain.route.data.response.KakaoTransportRouteResponseDto;
import com.yollo.TravelMate.domain.route.data.response.KakaoWalkwayRouteResponseDto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import lombok.RequiredArgsConstructor;

/**
 * 지도에 경로를 그리기 위한 길찾기 API. 카카오 REST 키가 브라우저로 나가지 않도록 서버가 대신 호출한다.
 * 좌표는 위도·경도 이름으로 받아 카카오의 X=경도, Y=위도 변환은 서비스에 맡긴다.
 */
@Validated
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/routes")
public class RouteController {

    private final KakaoRouteClient kakaoRouteClient;

    @GetMapping("/walkway")
    public KakaoWalkwayRouteResponseDto walkway(
            @DecimalMin("-90") @DecimalMax("90") @RequestParam("originLatitude") double originLatitude,
            @DecimalMin("-180") @DecimalMax("180") @RequestParam("originLongitude") double originLongitude,
            @DecimalMin("-90") @DecimalMax("90") @RequestParam("destinationLatitude") double destinationLatitude,
            @DecimalMin("-180") @DecimalMax("180") @RequestParam("destinationLongitude") double destinationLongitude,
            @RequestParam(name = "preference", defaultValue = "BROAD_FIRST") WalkwayRoutePreference preference) {
        return kakaoRouteClient.fetchWalkwayRoute(RouteRequestDto.builder()
                .origin(GeoPoint.of(originLatitude, originLongitude))
                .destination(GeoPoint.of(destinationLatitude, destinationLongitude))
                .walkwayPreference(preference)
                .build());
    }

    @GetMapping("/transport")
    public KakaoTransportRouteResponseDto transport(
            @DecimalMin("-90") @DecimalMax("90") @RequestParam("originLatitude") double originLatitude,
            @DecimalMin("-180") @DecimalMax("180") @RequestParam("originLongitude") double originLongitude,
            @DecimalMin("-90") @DecimalMax("90") @RequestParam("destinationLatitude") double destinationLatitude,
            @DecimalMin("-180") @DecimalMax("180") @RequestParam("destinationLongitude") double destinationLongitude) {
        return kakaoRouteClient.fetchTransportRoute(RouteRequestDto.builder()
                .origin(GeoPoint.of(originLatitude, originLongitude))
                .destination(GeoPoint.of(destinationLatitude, destinationLongitude))
                .build());
    }
}
