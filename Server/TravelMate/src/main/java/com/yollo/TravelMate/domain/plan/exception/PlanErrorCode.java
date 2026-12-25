package com.yollo.TravelMate.domain.plan.exception;

import org.springframework.http.HttpStatus;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 계획 생성 오류 코드. */
@Getter
@RequiredArgsConstructor
public enum PlanErrorCode implements ErrorType {

    NO_CANDIDATES(HttpStatus.NOT_FOUND, "ERR_PLAN_001", "검색 결과가 없어 플랜을 생성할 수 없습니다."),
    LLM_PARSE_FAILED(HttpStatus.UNPROCESSABLE_ENTITY, "ERR_PLAN_002", "AI 응답을 해석할 수 없습니다. 다시 시도해주세요."),
    EMPTY_PINS(HttpStatus.UNPROCESSABLE_ENTITY, "ERR_PLAN_003", "생성된 플랜에 장소가 없습니다."),
    ALL_HALLUCINATED(HttpStatus.UNPROCESSABLE_ENTITY, "ERR_PLAN_004", "유효한 장소를 찾지 못했습니다. 다시 시도해주세요.");

    private final HttpStatus httpStatus;
    private final String code;
    private final String message;
}
