package com.yollo.TravelMate.exceptions.handler;

import java.util.Set;

import org.springframework.http.ResponseEntity;

import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorResponse;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

/**
 * 특정 오류 코드만의 처리(헤더, 로그 수준, 알림 등). 기본 응답과 다른 코드만 구현을 둔다.
 * 구현이 없는 코드는 GlobalExceptionHandler가 기본 응답과 경고 로그로 처리한다.
 */
public interface ErrorCodeHandler {

    /** 이 핸들러가 맡는 코드. 다른 핸들러와 겹치면 서버가 뜨지 않는다. */
    Set<ErrorType> errorTypes();

    /** 응답을 만들고, 이 코드에 맞는 로그도 직접 남긴다. */
    ResponseEntity<ErrorResponse> handle(ErrorCodeException exception);
}
