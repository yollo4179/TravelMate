package com.yollo.TravelMate.domain.route.validation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.yollo.TravelMate.exceptions.errorCodes.ErrorCode;

class MapValidationCodeTest {

    // message의 오타는 컴파일러가 못 잡고 조용히 ERR_BAD_REQUEST로 떨어지므로 여기서 막는다.
    @Test
    void annotation_messages_name_real_error_codes() throws NoSuchMethodException {
        for (Class<?> annotation : Stream.of(Latitude.class, Longitude.class).toList()) {
            String message = (String) annotation.getMethod("message").getDefaultValue();
            assertThat(ErrorCode.fromName(message)).contains(ErrorCode.ROUTE_INVALID_REQUEST);
        }
    }
}
