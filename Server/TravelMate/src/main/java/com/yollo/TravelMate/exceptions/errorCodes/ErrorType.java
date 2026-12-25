package com.yollo.TravelMate.exceptions.errorCodes;

import org.springframework.http.HttpStatus;

/**
 * 오류 코드의 공통 모양. enum은 파일을 나눌 수 없으므로 분야별 enum(RouteErrorCode 등)이
 * 이 인터페이스를 구현해 파일 단위로 나뉜다. 예외·응답·핸들러는 이 타입만 안다.
 */
public interface ErrorType {

    HttpStatus getHttpStatus();

    String getCode();

    String getMessage();
}
