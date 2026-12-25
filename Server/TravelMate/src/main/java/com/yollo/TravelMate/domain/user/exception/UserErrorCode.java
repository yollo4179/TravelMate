package com.yollo.TravelMate.domain.user.exception;

import org.springframework.http.HttpStatus;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 사용자 오류 코드. */
@Getter
@RequiredArgsConstructor
public enum UserErrorCode implements ErrorType {

    DUPLICATED_USER_ID(HttpStatus.CONFLICT, "ERR_USER_001", "이미 존재하는 아이디입니다."),
    DUPLICATED_NICKNAME(HttpStatus.CONFLICT, "ERR_USER_002", "이미 존재하는 닉네임입니다."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "ERR_USER_003", "존재하지 않는 사용자입니다.");

    private final HttpStatus httpStatus;
    private final String code;
    private final String message;
}
