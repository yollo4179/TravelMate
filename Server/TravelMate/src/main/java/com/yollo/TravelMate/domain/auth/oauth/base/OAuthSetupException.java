package com.yollo.TravelMate.domain.auth.oauth.base;

/** Web social login cannot run because of server or provider-console settings, not because of the user's request. */
public class OAuthSetupException extends RuntimeException {
    public OAuthSetupException(String message) {
        super(message);
    }
}
