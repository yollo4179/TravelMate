package com.yollo.TravelMate.domain.place.client;


import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.RequestEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import com.yollo.TravelMate.domain.place.data.external.KakaoLocalExternalDto;
import com.yollo.TravelMate.domain.place.data.response.KakaoPlaceResponseDto;

import java.net.URI;
import java.util.List;

/**
 * 카카오 로컬 API(키워드 장소 검색) 연동 서비스.
 * REST API 키는 서버에만 보관하고, 안드로이드는 이 서비스가 노출하는
 * /api/places/search 엔드포인트만 호출한다.
 */
@Service
public class KakaoLocalApiClient {

    private static final int CONNECT_TIMEOUT_MILLIS = 2_000;
    private static final int READ_TIMEOUT_MILLIS = 3_000;

    private final RestClient restClient;
    private final String kakaoRestApiKey;

    public KakaoLocalApiClient(
            RestClient.Builder builder,
            @Value("${kakao.local.base-url:https://dapi.kakao.com}") String baseUrl,
            @Value("${kakao.rest-api-key:}") String kakaoRestApiKey
    ) {
        // 카카오가 늦으면 대화가 끝없이 기다리지 않고 다시 말해 달라고 할 수 있게 한다.
        var requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
        requests.setReadTimeout(READ_TIMEOUT_MILLIS);
        this.restClient = builder.baseUrl(baseUrl).requestFactory(requests).build();
        this.kakaoRestApiKey = kakaoRestApiKey;
    }

    /**
     * 키워드로 장소를 검색한다.
     * 예: GET /v2/local/search/keyword.json?query=경복궁
     */
    public List<KakaoPlaceResponseDto> searchByKeyword(String keyword) {
    	KakaoLocalExternalDto response = restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/v2/local/search/keyword.json")
                        .queryParam("query", "{keyword}")
                        .queryParam("size", 15)
                        .build(keyword))
                .header(HttpHeaders.AUTHORIZATION, "KakaoAK " + kakaoRestApiKey)
                .retrieve()
                .body(KakaoLocalExternalDto.class);

        return response == null ? List.of() : response.toDtoList();
    }
}
