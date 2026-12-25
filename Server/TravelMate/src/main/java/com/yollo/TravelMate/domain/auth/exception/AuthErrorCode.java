package com.yollo.TravelMate.domain.auth.exception;

import org.springframework.http.HttpStatus;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 인증·토큰 오류 코드. code 값은 웹·안드로이드가 토큰 갱신 분기에 쓰므로 바꾸지 않는다. */
@Getter
@RequiredArgsConstructor
public enum AuthErrorCode implements ErrorType {

    ACCESS_TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "ERR_ACCESS_TOKEN_EXPIRED", "Access token has expired. Please refresh."),
    REFRESH_TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "ERR_REFRESH_TOKEN_EXPIRED", "Refresh token has expired. Please login again."),
    TEMP_TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "ERR_TEMP_TOKEN_EXPIRED", "Signup time has expired. Please try again."),
    TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "ERR_TOKEN_INVALID", "Invalid or tampered access token."),
    REFRESH_TOKEN_MISMATCH(HttpStatus.UNAUTHORIZED, "ERR_USER_INVALID", "리프레시 토큰이 일치하지 않습니다.");

    private final HttpStatus httpStatus;
    private final String code;
    private final String message;
}
