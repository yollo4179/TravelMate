package com.yollo.TravelMate.domain.auth.oauth.base;

/**
 * Social login for the web: the browser goes to the provider's login page and comes back with an authorization code,
 * which the server exchanges for the ID token itself. The token then follows the same account lookup as the Android
 * login, so the same provider account is the same TravelMate user on both. Exactly one implementation supports each
 * provider.
 */
public interface OAuthWebProvider {
    boolean supports(String provider);

    /** The provider's login page; only redirect URIs this server allows are accepted. */
    String authorizeUrl(
            String redirectUri,
            String state
    );

    /** Exchanges the code at the provider and returns the ID token it issued, received over TLS from the provider. */
    String execute(
            String code,
            String redirectUri
    );
}
