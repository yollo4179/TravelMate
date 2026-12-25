package com.yollo.TravelMate.exceptions.handler;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

/** 오류 코드 → 코드별 핸들러 조회표. */
@Component
public class ErrorCodeHandlerRegistry {

    private final Map<ErrorType, ErrorCodeHandler> byErrorType;

    public ErrorCodeHandlerRegistry(List<ErrorCodeHandler> handlers) {
        // 한 코드를 두 핸들러가 맡으면 응답이 등록 순서에 따라 달라지므로 시작 시점에 막는다.
        this.byErrorType = handlers.stream()
                .flatMap(handler -> handler.errorTypes().stream()
                        .map(type -> Map.entry(type, handler)))
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (first, second) -> {
                            throw new IllegalStateException("오류 코드 핸들러 중복: "
                                    + first.getClass().getSimpleName() + ", " + second.getClass().getSimpleName());
                        }));
    }

    public Optional<ErrorCodeHandler> find(ErrorType errorType) {
        return Optional.ofNullable(byErrorType.get(errorType));
    }
}
