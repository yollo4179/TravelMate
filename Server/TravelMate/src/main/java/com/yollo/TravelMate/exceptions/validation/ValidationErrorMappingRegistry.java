package com.yollo.TravelMate.exceptions.validation;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import jakarta.validation.ConstraintViolation;

/** 검사 애너테이션 타입으로 매핑을 찾는 조회표. */
@Component
public class ValidationErrorMappingRegistry {

    private final Map<Class<? extends Annotation>, ValidationErrorMapping> byAnnotationType;

    public ValidationErrorMappingRegistry(List<ValidationErrorMapping> mappings) {
        // 한 애너테이션을 두 매핑이 맡으면 응답 코드가 등록 순서에 따라 달라지므로 시작 시점에 막는다.
        this.byAnnotationType = mappings.stream()
                .flatMap(mapping -> mapping.annotationTypes().stream()
                        .map(type -> Map.entry(type, mapping)))
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (first, second) -> {
                            throw new IllegalStateException("검사 애너테이션 매핑 중복: "
                                    + first.getClass().getSimpleName() + ", " + second.getClass().getSimpleName());
                        }));
    }

    public Optional<ValidationErrorMapping> find(ConstraintViolation<?> violation) {
        return Optional.ofNullable(byAnnotationType.get(
                violation.getConstraintDescriptor().getAnnotation().annotationType()));
    }
}
