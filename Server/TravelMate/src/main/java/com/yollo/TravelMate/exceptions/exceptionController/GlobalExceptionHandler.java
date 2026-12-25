package com.yollo.TravelMate.exceptions.exceptionController;

import java.util.Optional;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;
import com.yollo.TravelMate.domain.auth.exception.AuthErrorCode;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorResponse;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;
import com.yollo.TravelMate.exceptions.handler.ErrorCodeHandlerRegistry;
import com.yollo.TravelMate.exceptions.validation.ValidationErrorMapping;
import com.yollo.TravelMate.exceptions.validation.ValidationErrorMappingRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.jsonwebtoken.ExpiredJwtException;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import io.jsonwebtoken.JwtException;

@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	private final ValidationErrorMappingRegistry validationErrorMappingRegistry;
	private final ErrorCodeHandlerRegistry errorCodeHandlerRegistry;

	/************제공에러 핸들링***************/
	/*액세스 토큰 만료*/
	@ExceptionHandler(ExpiredJwtException.class)
    public ResponseEntity<ErrorResponse> handleExpiredJwtException(ExpiredJwtException e) {
        String subject = e.getClaims().getSubject();
        if ("TEMP_REGISTER_TOKEN".equals(subject)) {
            return createErrorResponse(AuthErrorCode.TEMP_TOKEN_EXPIRED);
        }
        String tokenType = e.getClaims().get("token_type", String.class);
        if ("refresh".equals(tokenType)) {
            return createErrorResponse(AuthErrorCode.REFRESH_TOKEN_EXPIRED);
        }
        return createErrorResponse(AuthErrorCode.ACCESS_TOKEN_EXPIRED);
    }
	
	
	/*jwt 위조 */
	@ExceptionHandler(JwtException.class)
    public ResponseEntity<ErrorResponse> handleJwtException(JwtException e) {
        return createErrorResponse(AuthErrorCode.TOKEN_INVALID);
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
        // 코드별 핸들러가 있으면 응답과 로그를 맡긴다. 없으면 기본 응답과 경고 로그.
        // 로그에 클라이언트가 받는 code를 남겨, 화면의 오류 문구로 서버 로그를 바로 찾게 한다.
        return errorCodeHandlerRegistry.find(e.getErrorCode())
                .map(handler -> handler.handle(e))
                .orElseGet(() -> {
                    log.warn("ErrorCodeException {} ({}): {}", e.getErrorCode().getCode(), e.getErrorCode().getHttpStatus().value(), e.getErrorCode().getMessage());
                    return createErrorResponse(e.getErrorCode());
                });
    }
	/************커스텀 에러******************/
	
	
	private static ResponseEntity<ErrorResponse> createErrorResponse(ErrorType errorType) {
        return new ResponseEntity<>(ErrorResponse.of(errorType), errorType.getHttpStatus());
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
	// 분야별 검사 애너테이션은 ValidationErrorMapping 구현이 코드와 이유를 정한다. 매핑이 없으면 ERR_BAD_REQUEST.
	@ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponse> handleConstraintViolation(ConstraintViolationException e) {
        Optional<ConstraintViolation<?>> violation = e.getConstraintViolations().stream().findFirst();
        Optional<ValidationErrorMapping> mapping = violation.flatMap(validationErrorMappingRegistry::find);
        if (mapping.isEmpty()) {
            log.warn("ConstraintViolation ERR_BAD_REQUEST: {}", e.getMessage());
            return ResponseEntity.badRequest().body(ErrorResponse.builder()
                    .status(400)
                    .code("ERR_BAD_REQUEST")
                    .message(violation.map(ConstraintViolation::getMessage).orElse("요청 값이 올바르지 않습니다."))
                    .build());
        }

        ErrorType errorCode = mapping.get().errorCode();
        String detail = mapping.get().detail(violation.get());
        log.warn("ConstraintViolation {}: {}", errorCode.getCode(), detail);
        return ResponseEntity.status(errorCode.getHttpStatus()).body(ErrorResponse.builder()
                .status(errorCode.getHttpStatus().value())
                .code(errorCode.getCode())
                .message(errorCode.getMessage())
                .detail(detail)
                .build());
    }
}
