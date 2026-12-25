package com.yollo.TravelMate.exceptions.exceptionController;

import java.util.Optional;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorCode;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.jsonwebtoken.ExpiredJwtException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import io.jsonwebtoken.JwtException;

@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	/************제공에러 핸들링***************/
	/*액세스 토큰 만료*/
	@ExceptionHandler(ExpiredJwtException.class)
    public ResponseEntity<ErrorResponse> handleExpiredJwtException(ExpiredJwtException e) {
        String subject = e.getClaims().getSubject();
        if ("TEMP_REGISTER_TOKEN".equals(subject)) {
            return createErrorResponse(ErrorCode.ERR_TEMP_TOKEN_EXPIRED);
        }
        String tokenType = e.getClaims().get("token_type", String.class);
        if ("refresh".equals(tokenType)) {
            return createErrorResponse(ErrorCode.ERR_REFRESH_TOKEN_EXPIRED);
        }
        return createErrorResponse(ErrorCode.ERR_ACCESS_TOKEN_EXPIRED);
    }
	
	
	/*jwt 위조 */
	@ExceptionHandler(JwtException.class)
    public ResponseEntity<ErrorResponse> handleJwtException(JwtException e) {
        ErrorCode errorCode = ErrorCode.ERR_TOKEN_INVALID;
        return createErrorResponse(errorCode);
    }

	/* 이상한 인자 전달 시 호출 */
	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<ErrorResponse> handleIllegalArgumentException(IllegalArgumentException e) {
		ErrorResponse response = ErrorResponse.builder()
				.status(400)
				.code("ERR_BAD_REQUEST")
				.message(e.getMessage())
				.build();
		return ResponseEntity.badRequest().body(response);
	}
	/************제공에러 핸들링***************/
	
	/************커스텀 에러******************/
	// Web social login cannot run because a server key or a provider-console setting is missing; users see why.
	@ExceptionHandler(com.yollo.TravelMate.domain.auth.oauth.base.OAuthSetupException.class)
	public ResponseEntity<ErrorResponse> handleOAuthSetupException(com.yollo.TravelMate.domain.auth.oauth.base.OAuthSetupException e) {
		ErrorResponse response = ErrorResponse.builder()
				.status(503)
				.code("ERR_OAUTH_SETUP")
				.message(e.getMessage())
				.build();
		return ResponseEntity.status(503).body(response);
	}

	@ExceptionHandler(ErrorCodeException.class)
    public ResponseEntity<ErrorResponse> handleErrorResponseException(ErrorCodeException e){
        // 클라이언트가 받는 code와 같은 값을 남겨, 화면의 오류 문구로 서버 로그를 바로 찾게 한다.
        log.warn("ErrorCodeException {} ({}): {}", e.getErrorCode().getCode(), e.getErrorCode().getHttpStatus().value(), e.getErrorCode().getMessage());
        return createErrorResponse(e.getErrorCode());
    }
	/************커스텀 에러******************/
	
	
	static ResponseEntity<ErrorResponse> createErrorResponse(ErrorCode errorCode) {
        ErrorResponse response = ErrorResponse.builder()
                .status(errorCode.getHttpStatus().value())
                .code(errorCode.getCode())
                .message(errorCode.getMessage())
                .build();
        return new ResponseEntity<>(response, errorCode.getHttpStatus());
    }
	
	
	
	
	@ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidationException(MethodArgumentNotValidException e) {
        String defaultMessage = e.getBindingResult().getFieldError().getDefaultMessage();
        
        ErrorResponse response = ErrorResponse.builder()
                .status(400)
                .code("ERR_BAD_REQUEST")
                .message(defaultMessage)
                .build();
                
        return ResponseEntity.badRequest().body(response);
    }

	// @Validated 컨트롤러의 @RequestParam 검사 실패. 처리하지 않으면 500과 스택 트레이스가 응답에 실린다.
	// 분야별 검사 애너테이션(@Latitude 등)은 message에 ErrorCode 이름을 담아, 핸들러를 늘리지 않고 그 분야의 코드로 응답한다.
	@ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponse> handleConstraintViolation(ConstraintViolationException e) {
        Optional<ConstraintViolation<?>> violation = e.getConstraintViolations().stream().findFirst();
        Optional<ErrorCode> errorCode = violation.flatMap(found -> ErrorCode.fromName(found.getMessage()));
        log.warn("ConstraintViolation {}: {}", errorCode.map(ErrorCode::getCode).orElse("ERR_BAD_REQUEST"), e.getMessage());
        if (errorCode.isPresent()) {
            return createErrorResponse(errorCode.get());
        }

        ErrorResponse response = ErrorResponse.builder()
                .status(400)
                .code("ERR_BAD_REQUEST")
                .message(violation.map(found -> found.getPropertyPath() + ": " + found.getMessage())
                        .orElse("요청 값이 올바르지 않습니다."))
                .build();
        return ResponseEntity.badRequest().body(response);
    }
}
