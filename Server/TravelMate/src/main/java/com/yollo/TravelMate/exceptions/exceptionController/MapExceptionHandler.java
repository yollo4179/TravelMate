package com.yollo.TravelMate.exceptions.exceptionController;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.yollo.TravelMate.exceptions.cumtom.MapException;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorCode;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorResponse;

/**
 * 지도 API(domain.route) 전용 예외 처리. GlobalExceptionHandler보다 먼저 적용된다.
 * 지도 오류에만 필요한 처리(외부 지도 API 장애 알림 등)는 respond()에 붙인다.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(basePackages = "com.yollo.TravelMate.domain.route")
public class MapExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(MapExceptionHandler.class);

	@ExceptionHandler(MapException.class)
	public ResponseEntity<ErrorResponse> handleMapException(MapException e) {
		return respond(e.getErrorCode(), e.getMessage());
	}

	private ResponseEntity<ErrorResponse> respond(
			ErrorCode errorCode,
			String cause) {
		log.warn("MapException {} ({}): {}", errorCode.getCode(), errorCode.getHttpStatus().value(), cause);
		return GlobalExceptionHandler.createErrorResponse(errorCode);
	}
}
