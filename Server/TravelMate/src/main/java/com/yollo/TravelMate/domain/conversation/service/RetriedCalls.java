package com.yollo.TravelMate.domain.conversation.service;

import com.yollo.TravelMate.ai.llm.observation.ObservationContext;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 위치를 나누는 동안 함께 묻는 짧은 LLM 호출. 바로 돌아오고, 실패하거나 제한 시간을 넘기면 예외로 끝난다. */
@Component
public class RetriedCalls {
    private static final int CALLS = 2;
    private final Duration timeout;
    private final ExecutorService calls = Executors.newFixedThreadPool(CALLS);

    public RetriedCalls(@Value("${travelmate.conversation.body-condition.timeout:5s}") Duration timeout) {
        this.timeout = timeout;
    }

    @PreDestroy
    void shutdown() {
        calls.shutdownNow();
    }

    <T> CompletableFuture<T> start(Supplier<T> call) {
        var context = ObservationContext.capture();
        return CompletableFuture.supplyAsync(() -> {
            try (var scope = ObservationContext.open(context)) {
                return retried(call);
            }
        }, calls).orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private static <T> T retried(Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException exception) {
            // 놓치면 무리한 곳을 추천할 수 있어 한 번 더 묻는다. 두 번을 합쳐도 제한 시간을 넘기지 않는다.
            return call.get();
        }
    }
}
