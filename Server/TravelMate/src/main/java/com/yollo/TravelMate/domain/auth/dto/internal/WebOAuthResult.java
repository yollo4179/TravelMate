package com.yollo.TravelMate.domain.auth.dto.internal;

/** A web social login either finished (login) or needs a nickname first (tempToken), exactly as on Android. */
public record WebOAuthResult(
        String tempToken,
        AuthLoginResultDto login
) {
    public boolean newUser() {
        return login == null;
    }
}
