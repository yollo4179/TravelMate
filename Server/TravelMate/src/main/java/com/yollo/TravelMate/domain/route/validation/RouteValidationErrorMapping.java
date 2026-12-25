package com.yollo.TravelMate.domain.route.validation;

import java.lang.annotation.Annotation;
import java.util.Set;
import java.util.stream.StreamSupport;

import org.springframework.stereotype.Component;

import com.yollo.TravelMate.domain.route.exception.RouteErrorCode;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorType;
import com.yollo.TravelMate.exceptions.validation.ValidationErrorMapping;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Path;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.metadata.ConstraintDescriptor;

/** 길찾기 좌표 검사(@Latitude, @Longitude) → RouteErrorCode.INVALID_REQUEST. */
@Component
public class RouteValidationErrorMapping implements ValidationErrorMapping {

    @Override
    public Set<Class<? extends Annotation>> annotationTypes() {
        return Set.of(Latitude.class, Longitude.class);
    }

    @Override
    public ErrorType errorCode() {
        return RouteErrorCode.INVALID_REQUEST;
    }

    /** 예: "originLatitude=95.0 (허용 -90~90)". 범위는 애너테이션 안의 @DecimalMin/@DecimalMax에서 읽어 한곳에서만 정한다. */
    @Override
    public String detail(ConstraintViolation<?> violation) {
        ConstraintDescriptor<?> descriptor = violation.getConstraintDescriptor();
        return "%s=%s (허용 %s~%s)".formatted(
                parameterName(violation.getPropertyPath()),
                violation.getInvalidValue(),
                bound(descriptor, DecimalMin.class),
                bound(descriptor, DecimalMax.class));
    }

    // 경로의 앞부분은 컨트롤러 메서드 이름(walkway.originLatitude)이라 밖으로 내보내지 않는다.
    private static String parameterName(Path path) {
        return StreamSupport.stream(path.spliterator(), false)
                .reduce((first, last) -> last)
                .map(Path.Node::getName)
                .orElse(path.toString());
    }

    private static Object bound(
            ConstraintDescriptor<?> descriptor,
            Class<? extends Annotation> boundType) {
        return descriptor.getComposingConstraints().stream()
                .filter(composing -> boundType.isInstance(composing.getAnnotation()))
                .map(composing -> composing.getAttributes().get("value"))
                .findFirst()
                .orElse("?");
    }
}
