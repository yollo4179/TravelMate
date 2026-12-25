package com.yollo.TravelMate.domain.route.client;

import java.util.function.UnaryOperator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

import com.yollo.TravelMate.domain.route.data.request.RouteRequestDto;
import com.yollo.TravelMate.domain.route.exception.RouteErrorCode;
import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;

/**
 * 카카오맵 경로 조회 API(dapi.kakao.com/v2/routing/*) 공통 호출부.
 * 인증 헤더와 오류 변환을 한곳에 두어 도보·대중교통 서비스가 같은 규칙으로 실패하게 한다.
 * 앱 콘솔의 [카카오맵] 사용 설정이 ON이어야 하며, 키는 서버의 kakao.rest-api-key만 쓴다.
 */
@Component
public class KakaoRoutingGateway {

    private static final Logger log = LoggerFactory.getLogger(KakaoRoutingGateway.class);

    private static final String COORDINATE_SYSTEM = "WGS84";
    private static final String QUOTA_EXCEEDED_CODE = "\"code\":-10";
    private static final String QUOTA_EXCEEDED_MESSAGE = "API limit has been exceeded";

    private final RestClient restClient;
    private final String restApiKey;

    public KakaoRoutingGateway(
            RestClient.Builder builder,
            @Value("${kakao.route.base-url:https://dapi.kakao.com}") String baseUrl,
            @Value("${kakao.rest-api-key:}") String restApiKey) {
        this.restClient = builder.baseUrl(baseUrl).build();
        this.restApiKey = restApiKey;
    }

    /** 도보·대중교통이 같이 쓰는 출발·도착 파라미터. 좌표는 X=경도, Y=위도(WGS84). */
    public static UriBuilder endpointParams(
            UriBuilder uriBuilder,
            RouteRequestDto request) {
        uriBuilder.queryParam("start_x", request.origin().longitude())
                .queryParam("start_y", request.origin().latitude())
                .queryParam("end_x", request.destination().longitude())
                .queryParam("end_y", request.destination().latitude())
                .queryParam("input_coord", COORDINATE_SYSTEM)
                .queryParam("output_coord", COORDINATE_SYSTEM);

        if (request.origin().name() != null) {
            uriBuilder.queryParam("s_name", request.origin().name());
        }
        if (request.destination().name() != null) {
            uriBuilder.queryParam("e_name", request.destination().name());
        }
        return uriBuilder;
    }

    public <T> T get(
            String path,
            UnaryOperator<UriBuilder> queryParams,
            Class<T> responseType) {
        if (restApiKey == null || restApiKey.isBlank()) {
            log.error("kakao.rest-api-key가 비어 있어 카카오 길찾기를 호출할 수 없습니다.");
            throw new ErrorCodeException(RouteErrorCode.SERVER_UNAVAILABLE);
        }

        try {
            T response = restClient.get()
                    .uri(uriBuilder -> queryParams.apply(uriBuilder.path(path)).build())
                    .header(HttpHeaders.AUTHORIZATION, "KakaoAK " + restApiKey)
                    .retrieve()
                    .body(responseType);
            if (response == null) {
                log.error("카카오 길찾기 응답 본문이 비어 있습니다: {}", path);
                throw new ErrorCodeException(RouteErrorCode.SERVER_UNAVAILABLE);
            }
            return response;

        } catch (HttpClientErrorException exception) {
            throw translate(path, exception);
        } catch (RestClientException exception) {
            log.error("카카오 길찾기 호출 실패 {}: {}", path, exception.getMessage());
            throw new ErrorCodeException(RouteErrorCode.SERVER_UNAVAILABLE);
        }
    }

    // 카카오는 쿼터 초과를 HTTP 400 + 에러 코드 -10으로 알린다. 일반 400과 구분해야 호출자가 재시도를 멈출 수 있다.
    private static ErrorCodeException translate(
            String path,
            HttpClientErrorException exception) {
        String body = exception.getResponseBodyAsString();
        if (body.contains(QUOTA_EXCEEDED_CODE) || body.contains(QUOTA_EXCEEDED_MESSAGE)) {
            log.warn("카카오 길찾기 쿼터 초과: {}", path);
            return new ErrorCodeException(RouteErrorCode.QUOTA_EXCEEDED);
        }
        if (exception.getStatusCode().value() == 400) {
            log.warn("카카오 길찾기 잘못된 요청 {}: {}", path, body);
            return new ErrorCodeException(RouteErrorCode.INVALID_REQUEST);
        }
        log.error("카카오 길찾기 HTTP {} {}: {}", exception.getStatusCode().value(), path, body);
        return new ErrorCodeException(RouteErrorCode.SERVER_UNAVAILABLE);
    }
}
