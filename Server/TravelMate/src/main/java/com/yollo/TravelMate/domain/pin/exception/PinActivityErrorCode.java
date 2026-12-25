package com.yollo.TravelMate.domain.pin.exception;

import org.springframework.http.HttpStatus;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 핀 세부 활동(극소 계획) 오류 코드. */
@Getter
@RequiredArgsConstructor
public enum PinActivityErrorCode implements ErrorType {

    LLM_PARSE_FAILED(HttpStatus.UNPROCESSABLE_ENTITY, "ERR_PIN_ACT_001", "AI 응답을 해석할 수 없습니다. 다시 시도해주세요."),
    EMPTY(HttpStatus.UNPROCESSABLE_ENTITY, "ERR_PIN_ACT_002", "생성된 세부 활동이 없습니다."),
    PIN_MISMATCH(HttpStatus.UNPROCESSABLE_ENTITY, "ERR_PIN_ACT_003", "요청한 핀과 다른 응답이 생성되었습니다. 다시 시도해주세요."),
    HALLUCINATION_SUSPECTED(HttpStatus.UNPROCESSABLE_ENTITY, "ERR_PIN_ACT_004", "장소 정보가 부족하여 신뢰할 수 있는 세부 활동을 생성하지 못했습니다.");

    private final HttpStatus httpStatus;
    private final String code;
    private final String message;
}
