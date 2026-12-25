package com.yollo.TravelMate.domain.route.exception;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorResponse;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;
import com.yollo.TravelMate.exceptions.handler.ErrorCodeHandler;

/**
 * 카카오 길찾기 쿼터 초과 → 429 + Retry-After.
 * 카카오 일일 쿼터는 한국 시간 자정에 초기화되므로 그때까지 다시 부르지 말라고 알린다.
 */
@Component
public class RouteQuotaExceededHandler implements ErrorCodeHandler {

    private static final Logger log = LoggerFactory.getLogger(RouteQuotaExceededHandler.class);
    private static final ZoneId QUOTA_RESET_ZONE = ZoneId.of("Asia/Seoul");

    @Override
    public Set<ErrorType> errorTypes() {
        return Set.of(RouteErrorCode.QUOTA_EXCEEDED);
    }

    @Override
    public ResponseEntity<ErrorResponse> handle(ErrorCodeException exception) {
        long retryAfterSeconds = secondsUntilQuotaReset(ZonedDateTime.now(QUOTA_RESET_ZONE));
        log.warn("ErrorCodeException {} ({}): retry after {}s",
                exception.getErrorCode().getCode(),
                exception.getErrorCode().getHttpStatus().value(),
                retryAfterSeconds);
        return ResponseEntity.status(exception.getErrorCode().getHttpStatus())
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds))
                .body(ErrorResponse.of(exception.getErrorCode()));
    }

    static long secondsUntilQuotaReset(ZonedDateTime now) {
        ZonedDateTime nextReset = now.withZoneSameInstant(QUOTA_RESET_ZONE)
                .toLocalDate()
                .plusDays(1)
                .atStartOfDay(QUOTA_RESET_ZONE);
        return Duration.between(now, nextReset).toSeconds();
    }
}
