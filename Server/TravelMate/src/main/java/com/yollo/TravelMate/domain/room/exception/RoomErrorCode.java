package com.yollo.TravelMate.domain.room.exception;

import org.springframework.http.HttpStatus;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 방 오류 코드. */
@Getter
@RequiredArgsConstructor
public enum RoomErrorCode implements ErrorType {

    NOT_FOUND(HttpStatus.NOT_FOUND, "ERR_ROOM_001", "존재하지 않는 방입니다."),
    INVALID_PASSWORD(HttpStatus.BAD_REQUEST, "ERR_ROOM_002", "비밀번호가 일치하지 않습니다."),
    MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND, "ERR_ROOM_003", "방에 참여하고 있지 않은 사용자입니다.");

    private final HttpStatus httpStatus;
    private final String code;
    private final String message;
}
