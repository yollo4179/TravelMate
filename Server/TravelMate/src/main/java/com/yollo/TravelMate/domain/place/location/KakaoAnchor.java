package com.yollo.TravelMate.domain.place.location;

/**
 * 카카오에서 찾은 기준 위치 가운데 저장해도 되는 것. 좌표와 주소가 필요하면 이 값으로 카카오를 다시 부른다.
 *
 * @param name 사용자가 말한 이름
 * @param city 이름과 함께 말한 구, 없으면 null
 * @param placeId 카카오 장소 ID. 여러 곳이라 아직 고르지 않았으면 null
 */
public record KakaoAnchor(
        String name,
        String city,
        String placeId
) {}
