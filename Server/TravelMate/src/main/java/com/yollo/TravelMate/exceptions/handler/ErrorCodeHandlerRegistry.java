package com.yollo.TravelMate.exceptions.handler;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

/**
 * 오류 코드 → 코드별 핸들러 조회표.
 * 서버 시작 시 @Component ErrorCodeHandler 구현들을 받아 Map으로 만들고, 요청마다 find()로 찾는다.
 * 핸들러가 없는 코드는 조회 결과가 비고, 그때 GlobalExceptionHandler가 기본 처리한다.
 */
@Component
public class ErrorCodeHandlerRegistry {

    /** 오류 코드 → 그 코드를 맡은 핸들러. 핸들러가 있는 코드만 들어 있다. */
    private final Map<ErrorType, ErrorCodeHandler> byErrorType;

    /** Spring이 모든 ErrorCodeHandler 구현을 넣어 주면, 각 핸들러가 맡은 코드를 펼쳐 표를 만든다. */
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

    /** 이 코드를 맡은 핸들러. 없으면 비어 있고, 그때는 기본 처리한다. */
    public Optional<ErrorCodeHandler> find(ErrorType errorType) {
        return Optional.ofNullable(byErrorType.get(errorType));
    }
}
