package com.yollo.TravelMate.domain.route.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.yollo.TravelMate.domain.route.exception.RouteErrorCode;
import com.yollo.TravelMate.exceptions.validation.ValidationErrorMappingRegistry;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;

class RouteValidationErrorMappingTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private record Coordinate(@Latitude double latitude, @Longitude double longitude) {
    }

    private static ConstraintViolation<Coordinate> onlyViolation(Coordinate coordinate) {
        Set<ConstraintViolation<Coordinate>> violations = VALIDATOR.validate(coordinate);
        assertThat(violations).hasSize(1);
        return violations.iterator().next();
    }

    @Test
    void out_of_range_coordinate_maps_to_route_code_with_reason() {
        ValidationErrorMappingRegistry mappings = new ValidationErrorMappingRegistry(List.of(new RouteValidationErrorMapping()));

        ConstraintViolation<Coordinate> latitude = onlyViolation(new Coordinate(95, 127));
        assertThat(mappings.find(latitude)).get()
                .satisfies(mapping -> {
                    assertThat(mapping.errorCode()).isEqualTo(RouteErrorCode.INVALID_REQUEST);
                    assertThat(mapping.detail(latitude)).isEqualTo("latitude=95.0 (허용 -90~90)");
                });

        ConstraintViolation<Coordinate> longitude = onlyViolation(new Coordinate(37.5, -180.5));
        assertThat(mappings.find(longitude).map(mapping -> mapping.detail(longitude)))
                .contains("longitude=-180.5 (허용 -180~180)");
        assertThat(VALIDATOR.validate(new Coordinate(90, -180))).isEmpty();
    }

    @Test
    void same_annotation_in_two_mappings_fails_at_startup() {
        assertThatThrownBy(() -> new ValidationErrorMappingRegistry(
                List.of(new RouteValidationErrorMapping(), new RouteValidationErrorMapping())))
                .isInstanceOf(IllegalStateException.class);
    }
}
