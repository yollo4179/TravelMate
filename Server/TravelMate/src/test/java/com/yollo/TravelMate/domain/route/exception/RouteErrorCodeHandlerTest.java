package com.yollo.TravelMate.domain.route.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorResponse;
import com.yollo.TravelMate.exceptions.handler.ErrorCodeHandlerRegistry;

class RouteErrorCodeHandlerTest {

    private final ErrorCodeHandlerRegistry handlers = new ErrorCodeHandlerRegistry(List.of(
            new RouteQuotaExceededHandler(),
            new RouteServerUnavailableHandler()));

    @Test
    void each_route_code_finds_its_own_handler_and_others_fall_back() {
        assertThat(handlers.find(RouteErrorCode.QUOTA_EXCEEDED)).get().isInstanceOf(RouteQuotaExceededHandler.class);
        assertThat(handlers.find(RouteErrorCode.SERVER_UNAVAILABLE)).get().isInstanceOf(RouteServerUnavailableHandler.class);
        assertThat(handlers.find(RouteErrorCode.INVALID_REQUEST)).isEmpty();
    }

    @Test
    void quota_exceeded_answers_429_with_retry_after() {
        ResponseEntity<ErrorResponse> response = handlers.find(RouteErrorCode.QUOTA_EXCEEDED).orElseThrow()
                .handle(new ErrorCodeException(RouteErrorCode.QUOTA_EXCEEDED));

        assertThat(response.getStatusCode().value()).isEqualTo(429);
        assertThat(response.getBody().getCode()).isEqualTo("ERR_ROUTE_002");
        long retryAfter = Long.parseLong(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        assertThat(retryAfter).isBetween(1L, 86_400L);
    }

    @Test
    void retry_after_counts_to_next_seoul_midnight_from_any_zone() {
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        assertThat(RouteQuotaExceededHandler.secondsUntilQuotaReset(ZonedDateTime.of(2026, 12, 25, 23, 59, 0, 0, seoul)))
                .isEqualTo(60);
        assertThat(RouteQuotaExceededHandler.secondsUntilQuotaReset(ZonedDateTime.of(2026, 12, 25, 0, 0, 0, 0, seoul)))
                .isEqualTo(86_400);
        // 서버가 UTC로 돌아도 기준은 한국 자정: UTC 14:30 = 서울 23:30
        assertThat(RouteQuotaExceededHandler.secondsUntilQuotaReset(ZonedDateTime.of(2026, 12, 25, 14, 30, 0, 0, ZoneId.of("UTC"))))
                .isEqualTo(1_800);
    }

    @Test
    void same_code_in_two_handlers_fails_at_startup() {
        assertThatThrownBy(() -> new ErrorCodeHandlerRegistry(List.of(
                new RouteQuotaExceededHandler(),
                new RouteQuotaExceededHandler())))
                .isInstanceOf(IllegalStateException.class);
    }
}
