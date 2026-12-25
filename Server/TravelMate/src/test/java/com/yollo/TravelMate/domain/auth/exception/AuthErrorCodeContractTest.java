package com.yollo.TravelMate.domain.auth.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AuthErrorCodeContractTest {

    // 웹·안드로이드가 이 문자열로 토큰 갱신·재로그인을 분기한다. 바뀌면 앱이 갱신하지 못하고 사용자가 로그아웃된다.
    @Test
    void token_codes_read_by_clients_stay_the_same() {
        assertThat(AuthErrorCode.ACCESS_TOKEN_EXPIRED.getCode()).isEqualTo("ERR_ACCESS_TOKEN_EXPIRED");
        assertThat(AuthErrorCode.REFRESH_TOKEN_EXPIRED.getCode()).isEqualTo("ERR_REFRESH_TOKEN_EXPIRED");
        assertThat(AuthErrorCode.TEMP_TOKEN_EXPIRED.getCode()).isEqualTo("ERR_TEMP_TOKEN_EXPIRED");
    }
}
