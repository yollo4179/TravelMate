package com.yollo.TravelMate.exceptions.validation;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import jakarta.validation.ConstraintViolation;

/**
 * 검사 애너테이션 타입 → 오류 매핑 조회표.
 * 서버 시작 시 @Component ValidationErrorMapping 구현들을 받아 Map으로 만들고,
 * ConstraintViolationException이 나면 위반된 애너테이션 타입으로 find()한다. 없으면 ERR_BAD_REQUEST로 응답한다.
 */
@Component
public class ValidationErrorMappingRegistry {

    /** 검사 애너테이션 타입 → 그 애너테이션을 맡은 매핑. 매핑이 있는 애너테이션만 들어 있다. */
    private final Map<Class<? extends Annotation>, ValidationErrorMapping> byAnnotationType;

    /** Spring이 모든 ValidationErrorMapping 구현을 넣어 주면, 각 매핑이 맡은 애너테이션을 펼쳐 표를 만든다. */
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

    /** 위반된 애너테이션을 맡은 매핑. 없으면 비어 있고, 그때는 ERR_BAD_REQUEST로 응답한다. */
    public Optional<ValidationErrorMapping> find(ConstraintViolation<?> violation) {
        return Optional.ofNullable(byAnnotationType.get(
                violation.getConstraintDescriptor().getAnnotation().annotationType()));
    }
}
