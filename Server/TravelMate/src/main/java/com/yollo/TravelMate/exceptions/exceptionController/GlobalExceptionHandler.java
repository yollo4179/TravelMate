package com.yollo.TravelMate.exceptions.exceptionController;

import java.util.Optional;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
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

/**
 * 컨트롤러 밖으로 나온 예외를 모두 받아 ErrorResponse로 바꾸는 입구.
 * 토큰·인자·소셜 로그인 설정·DTO 검증 예외는 여기서 직접 응답하고,
 * ErrorCodeException은 ErrorCodeHandlerRegistry에서, 검사 애너테이션 위반은 ValidationErrorMappingRegistry에서
 * 분야별 처리를 찾아 맡긴다. 찾지 못하면 기본 응답을 보낸다. 오류 코드 목록은 MDs/error_codes.md.
 */
@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

	/** 기본 처리 경로의 경고 로그. 코드별 핸들러가 있는 코드는 그 핸들러가 직접 로그를 남긴다. */
	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	/** 검사 애너테이션 위반을 분야 오류 코드와 자세한 이유로 바꿀 때 찾는 조회표. */
	private final ValidationErrorMappingRegistry validationErrorMappingRegistry;
	/** ErrorCodeException의 코드에 특별 처리 핸들러가 있는지 찾는 조회표. */
	private final ErrorCodeHandlerRegistry errorCodeHandlerRegistry;

	/************제공에러 핸들링***************/
	/**
	 * 만료된 JWT → 401. 클라이언트가 토큰 종류별로 다르게 대응하므로 셋으로 나눈다:
	 * 가입용 임시 토큰은 ERR_TEMP_TOKEN_EXPIRED(가입 재시작), 리프레시 토큰은 ERR_REFRESH_TOKEN_EXPIRED(재로그인),
	 * 그 밖의 액세스 토큰은 ERR_ACCESS_TOKEN_EXPIRED(토큰 갱신).
	 */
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
	
	
	/** 위조·손상되어 검증할 수 없는 JWT → 401 ERR_TOKEN_INVALID. 만료는 위 핸들러가 먼저 받는다. */
	@ExceptionHandler(JwtException.class)
    public ResponseEntity<ErrorResponse> handleJwtException(JwtException e) {
        return createErrorResponse(AuthErrorCode.TOKEN_INVALID);
    }

	/** 잘못된 인자(IllegalArgumentException) → 400 ERR_BAD_REQUEST. 예외 메시지를 그대로 문구로 보낸다. */
	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<ErrorResponse> handleIllegalArgumentException(IllegalArgumentException e) {
		ErrorResponse response = ErrorResponse.builder()
				.status(400)
				.code("ERR_BAD_REQUEST")
				.message(e.getMessage())
				.build();
		return ResponseEntity.badRequest().body(response);
	}

	/**
	 * 형식이 틀린 본문이나 요청 값 → 400 ERR_BAD_REQUEST.
	 * 예외 문구에는 거절한 값(예: 현재 좌표)이 들어 있어 응답에도 로그에도 쓰지 않는다.
	 */
	@ExceptionHandler({
			MismatchedInputException.class,
			JsonParseException.class,
			MethodArgumentTypeMismatchException.class
	})
	public ResponseEntity<ErrorResponse> handleMalformedRequest() {
		return ResponseEntity.badRequest().body(ErrorResponse.builder()
				.status(400)
				.code("ERR_BAD_REQUEST")
				.message("요청 형식이 올바르지 않습니다.")
				.build());
	}
	/************제공에러 핸들링***************/
	
	/************커스텀 에러******************/
	/**
	 * 소셜 로그인 서버 설정 누락(OAuthSetupException) → 503 ERR_OAUTH_SETUP.
	 * 서버 키나 제공자 콘솔 설정이 빠져 웹 소셜 로그인을 할 수 없을 때, 사용자에게 이유를 보여 준다.
	 */
	@ExceptionHandler(com.yollo.TravelMate.domain.auth.oauth.base.OAuthSetupException.class)
	public ResponseEntity<ErrorResponse> handleOAuthSetupException(com.yollo.TravelMate.domain.auth.oauth.base.OAuthSetupException e) {
		ErrorResponse response = ErrorResponse.builder()
				.status(503)
				.code("ERR_OAUTH_SETUP")
				.message(e.getMessage())
				.build();
		return ResponseEntity.status(503).body(response);
	}

	/** 서비스가 던진 ErrorCodeException → 그 코드의 상태·code·문구. 코드별 핸들러가 있으면 그 핸들러가 응답한다. */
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
	
	
	/** 오류 코드에 정해진 상태·code·문구로 기본 응답을 만든다. */
	private static ResponseEntity<ErrorResponse> createErrorResponse(ErrorType errorType) {
        return new ResponseEntity<>(ErrorResponse.of(errorType), errorType.getHttpStatus());
    }
	
	
	
	
	/** @Valid 요청 DTO 검증 실패 → 400 ERR_BAD_REQUEST. 처음 틀린 필드의 검사 문구를 보낸다. */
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

	/**
	 * @Validated 컨트롤러의 @RequestParam 검사 실패 → 분야 오류 코드 + detail, 매핑이 없으면 400 ERR_BAD_REQUEST.
	 * 처리하지 않으면 500과 스택 트레이스가 응답에 실린다.
	 * 분야별 검사 애너테이션(@Latitude 등)은 ValidationErrorMapping 구현이 코드와 이유를 정한다.
	 */
	@ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponse> handleConstraintViolation(ConstraintViolationException e) {
        Optional<ConstraintViolation<?>> violation = e.getConstraintViolations().stream().findFirst();
        Optional<ValidationErrorMapping> mapping = violation.flatMap(me -> validationErrorMappingRegistry.find(me));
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
