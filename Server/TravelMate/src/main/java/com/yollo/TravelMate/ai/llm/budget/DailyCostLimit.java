package com.yollo.TravelMate.ai.llm.budget;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.yollo.TravelMate.ai.llm.budget.TokenBudgetException.Reason;
import com.yollo.TravelMate.redis.RedisKeyType;

/**
 * 하루(한국 시간)에 쓸 수 있는 LLM 비용의 상한. 부르기 전에 최대 비용을 먼저 더해 두고 넘으면 부르지 않으며, 끝나면 실제 사용량으로 고친다.
 * 서버를 다시 켜거나 여러 대여도 같은 값을 쓰도록 Redis에 둔다. Redis가 응답하지 않으면 비용을 셀 수 없으므로 부르지 않는다.
 */
@Component
public class DailyCostLimit {

    private static final ZoneId BILLING_ZONE = ZoneId.of("Asia/Seoul");
    private static final Duration KEPT = Duration.ofDays(2);
    private static final BigDecimal MICROS_PER_DOLLAR = BigDecimal.valueOf(1_000_000);

    private final StringRedisTemplate redis;
    private final long limitMicros;
    private final Map<String, Price> prices;
    private final Clock clock;

    /** 100만 토큰당 달러. 토큰 하나당 100만분의 1달러와 같은 숫자다. */
    private record Price(
            BigDecimal input,
            BigDecimal output
    ) {
        long micros(
                long inputTokens,
                long outputTokens
        ) {
            return input.multiply(BigDecimal.valueOf(inputTokens))
                    .add(output.multiply(BigDecimal.valueOf(outputTokens)))
                    .setScale(0, RoundingMode.CEILING).longValueExact();
        }
    }

    /** 미리 더해 둔 비용. 비용을 세지 않는 호출이면 null이다. */
    public record Reservation(
            String key,
            long micros,
            String model
    ) {}

    /** @param prices "모델=입력/출력" 목록, 100만 토큰당 달러 */
    @Autowired
    public DailyCostLimit(
            StringRedisTemplate redis,
            @Value("${travelmate.llm.daily-cost.limit-usd:1.00}") BigDecimal limitUsd,
            @Value("${travelmate.llm.daily-cost.prices:}") String prices
    ) {
        this(redis, limitUsd, prices, Clock.system(BILLING_ZONE));
    }

    DailyCostLimit(
            StringRedisTemplate redis,
            BigDecimal limitUsd,
            String prices,
            Clock clock
    ) {
        this.redis = redis;
        this.limitMicros = limitUsd.multiply(MICROS_PER_DOLLAR).longValue();
        this.prices = Arrays.stream(prices.split(","))
                .map(String::strip)
                .filter(entry -> !entry.isEmpty())
                .map(entry -> entry.split("[=/]"))
                .collect(Collectors.toUnmodifiableMap(entry -> entry[0].strip(), entry -> new Price(new BigDecimal(entry[1].strip()), new BigDecimal(entry[2].strip()))));
        this.clock = clock;
    }

    Reservation reserve(
            TokenBudget.Limits limits,
            TokenBudget.Count count
    ) {
        if (!limits.provider().billed()) return null;
        Price price = prices.get(limits.model());
        if (price == null) throw new TokenBudgetException(Reason.PRICE_UNKNOWN);
        var reservation = new Reservation(
                RedisKeyType.LLM_DAILY_COST.make(LocalDate.now(clock)),
                price.micros(count.inputTokens(), limits.outputReservation()),
                limits.model()
        );
        Long total = redis.opsForValue().increment(reservation.key(), reservation.micros());
        redis.expire(reservation.key(), KEPT);
        if (total > limitMicros) {
            release(reservation);
            throw new TokenBudgetException(Reason.DAILY_COST_LIMIT);
        }
        return reservation;
    }

    /** 사용량을 받지 못했으면 청구됐을 수 있으므로 더해 둔 최대 비용을 그대로 둔다. */
    void settle(
            Reservation reservation,
            TokenBudget.Usage usage
    ) {
        if (reservation == null || usage.inputTokens() == null || usage.outputTokens() == null) return;
        long used = prices.get(reservation.model()).micros(usage.inputTokens(), usage.outputTokens());
        redis.opsForValue().increment(reservation.key(), used - reservation.micros());
    }

    /** 공급자가 요청을 거절해 청구되지 않은 호출. */
    void release(Reservation reservation) {
        if (reservation != null) redis.opsForValue().increment(reservation.key(), -reservation.micros());
    }
}
