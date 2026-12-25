package com.yollo.TravelMate.exceptions.validation;

import java.lang.annotation.Annotation;
import java.util.Set;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;

import jakarta.validation.ConstraintViolation;

/**
 * 분야별 검사 애너테이션 → 오류 코드(ErrorType)와 자세한 이유. 분야마다 구현을 하나 두면
 * GlobalExceptionHandler를 고치지 않고 그 분야의 코드로 응답한다.
 */
public interface ValidationErrorMapping {

    /** 이 매핑이 맡는 검사 애너테이션. 다른 매핑과 겹치면 서버가 뜨지 않는다. */
    Set<Class<? extends Annotation>> annotationTypes();

    /** 맡은 애너테이션이 위반됐을 때 응답할 오류 코드. */
    ErrorType errorCode();

    /** 어느 값이 왜 틀렸는지. 응답 detail과 서버 로그에 쓴다. */
    String detail(ConstraintViolation<?> violation);
}
