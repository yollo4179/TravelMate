package com.yollo.TravelMate.ai.llm.budget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.ai.llm.base.LlmProvider;
import com.yollo.TravelMate.ai.llm.base.LlmTurn;
import com.yollo.TravelMate.ai.llm.budget.TokenBudgetException.Reason;
import com.yollo.TravelMate.ai.llm.observation.ExecutionRecorder;
import com.yollo.TravelMate.ai.llm.observation.ObservationContext;

class DailyCostLimitTest {

    private static final String MODEL = "paid-model";
    private static final String DAY = "travel_mate:llm:daily_cost_micros:2026-12-26";
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, Long> stored = new HashMap<>();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void redisCounts() {
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.increment(anyString(), anyLong())).thenAnswer(call -> stored.merge(call.getArgument(0), call.getArgument(1), Long::sum));
    }

    // 최대 비용 = 입력 1000개 x $1 + 출력 100개 x $2 (100만 토큰당) = 1,200마이크로달러, 실제 = 500 + 10 x 2 = 520.
    @Test
    void theDayStopsBeforeACallThatCouldPassTheLimitAndStartsAgainTheNextDay() {
        call("2026-12-26T00:00:00Z", MODEL, LlmProvider.OPENAI, this::answer);
        assertThat(stored).containsEntry(DAY, 520L);
        call("2026-12-26T01:00:00Z", MODEL, LlmProvider.OPENAI, this::answer);

        assertThatThrownBy(() -> call("2026-12-26T14:59:00Z", MODEL, LlmProvider.OPENAI, () -> {
            throw new AssertionError("상한을 넘을 수 있는 호출을 보냈다");
        })).isInstanceOfSatisfying(TokenBudgetException.class, stop -> assertThat(stop.reason()).isEqualTo(Reason.DAILY_COST_LIMIT));
        assertThat(stored).containsEntry(DAY, 1040L);

        // 한국 시간으로 27일 0시.
        call("2026-12-26T15:00:00Z", MODEL, LlmProvider.OPENAI, this::answer);
        assertThat(stored).containsEntry("travel_mate:llm:daily_cost_micros:2026-12-27", 520L);
    }

    @Test
    void aRejectedCallIsNotChargedButAnUnknownOutcomeStaysCounted() {
        assertThatThrownBy(() -> call("2026-12-26T00:00:00Z", MODEL, LlmProvider.OPENAI, () -> {
            throw new ProviderRejectedException("status=429");
        })).isInstanceOf(ProviderRejectedException.class);
        assertThat(stored).containsEntry(DAY, 0L);

        assertThatThrownBy(() -> call("2026-12-26T00:00:00Z", MODEL, LlmProvider.OPENAI, () -> {
            throw new IllegalStateException("연결이 끊김");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(stored).containsEntry(DAY, 1200L);
    }

    @Test
    void aPaidModelWithoutAPriceIsNotCalledAndAFreeProviderIsNotCounted() {
        assertThatThrownBy(() -> call("2026-12-26T00:00:00Z", "unknown-model", LlmProvider.OPENAI, this::answer))
                .isInstanceOfSatisfying(TokenBudgetException.class, stop -> assertThat(stop.reason()).isEqualTo(Reason.PRICE_UNKNOWN));
        call("2026-12-26T00:00:00Z", "local-model", LlmProvider.QWEN, this::answer);
        assertThat(stored).isEmpty();
    }

    private JsonNode answer() {
        return mapper.createObjectNode();
    }

    private LlmTurn call(
            String time,
            String model,
            LlmProvider provider,
            Supplier<JsonNode> inference
    ) {
        var limit = new DailyCostLimit(redis, new BigDecimal("0.0018"), MODEL + "=1.00/2.00", Clock.fixed(Instant.parse(time), ZoneId.of("Asia/Seoul")));
        var limits = TokenBudget.Limits.builder().provider(provider).model(model).contextTokens(10_000).outputReservation(100)
                .modelOutputLimit(100).limitsModel(model).limitsSource("test").build();
        try (var scope = ObservationContext.open(null)) {
            return new LlmCallGuard(mapper, new ExecutionRecorder("build/observations"), limit).call(
                    limits,
                    mapper.createObjectNode(),
                    () -> new TokenBudget.Count(1000, TokenBudget.Quality.CONFIRMED_API, "TEST", null, mapper.nullNode()),
                    inference,
                    response -> new TokenBudget.Receipt(new TokenBudget.Usage(500L, 10L, null, null), null, null),
                    response -> LlmTurn.builder().content("답").build()
            );
        }
    }
}
