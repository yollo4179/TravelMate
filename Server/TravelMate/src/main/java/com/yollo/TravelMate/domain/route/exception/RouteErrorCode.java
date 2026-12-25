package com.yollo.TravelMate.domain.route.exception;

import org.springframework.http.HttpStatus;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 길찾기 오류 코드. 응답 code(ERR_ROUTE_*)는 클라이언트와의 약속이라 바꾸지 않는다. */
@Getter
@RequiredArgsConstructor
public enum RouteErrorCode implements ErrorType {

    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "ERR_ROUTE_001", "길찾기 요청이 올바르지 않습니다."),
    QUOTA_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "ERR_ROUTE_002", "길찾기 API 사용량을 초과했습니다."),
    SERVER_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "ERR_ROUTE_003", "길찾기 서버에 연결할 수 없습니다.");

    private final HttpStatus httpStatus;
    private final String code;
    private final String message;
}
