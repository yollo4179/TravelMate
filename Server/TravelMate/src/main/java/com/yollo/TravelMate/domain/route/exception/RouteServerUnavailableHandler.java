package com.yollo.TravelMate.domain.route.exception;

import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorResponse;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;
import com.yollo.TravelMate.exceptions.handler.ErrorCodeHandler;

/**
 * 카카오 길찾기 서버 연결 실패 → 503, 에러 로그.
 * 사용자 입력이 아니라 외부 장애라 경고가 아닌 에러로 남긴다. 장애 알림은 여기에 붙인다.
 */
@Component
public class RouteServerUnavailableHandler implements ErrorCodeHandler {

    private static final Logger log = LoggerFactory.getLogger(RouteServerUnavailableHandler.class);

    @Override
    public Set<ErrorType> errorTypes() {
        return Set.of(RouteErrorCode.SERVER_UNAVAILABLE);
    }

    @Override
    public ResponseEntity<ErrorResponse> handle(ErrorCodeException exception) {
        log.error("ErrorCodeException {} ({}): {}",
                exception.getErrorCode().getCode(),
                exception.getErrorCode().getHttpStatus().value(),
                exception.getErrorCode().getMessage());
        return ResponseEntity.status(exception.getErrorCode().getHttpStatus())
                .body(ErrorResponse.of(exception.getErrorCode()));
    }
}
