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

import jakarta.validation.ConstraintViolationException;

/**
 * 지도 API(domain.route) 전용 예외 처리. GlobalExceptionHandler보다 먼저 적용되어
 * 컨트롤러의 좌표 검사 실패도 서비스 안의 검사와 같은 ROUTE_INVALID_REQUEST로 응답한다.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(basePackages = "com.yollo.TravelMate.domain.route")
public class MapExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(MapExceptionHandler.class);

	@ExceptionHandler(MapException.class)
	public ResponseEntity<ErrorResponse> handleMapException(MapException e) {
		return respond(e.getErrorCode(), e.getMessage());
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<ErrorResponse> handleConstraintViolation(ConstraintViolationException e) {
		return respond(ErrorCode.ROUTE_INVALID_REQUEST, e.getMessage());
	}

	private ResponseEntity<ErrorResponse> respond(
			ErrorCode errorCode,
			String cause) {
		log.warn("MapException {} ({}): {}", errorCode.getCode(), errorCode.getHttpStatus().value(), cause);
		return GlobalExceptionHandler.createErrorResponse(errorCode);
	}
}
