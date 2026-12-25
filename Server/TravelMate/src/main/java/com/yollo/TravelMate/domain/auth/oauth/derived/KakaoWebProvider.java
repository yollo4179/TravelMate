package com.yollo.TravelMate.domain.auth.oauth.derived;

import java.util.List;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.auth.oauth.base.OAuthSetupException;
import com.yollo.TravelMate.domain.auth.oauth.base.OAuthWebProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Kakao Login for the web, in the same Kakao app the Android app and the map use, so the Kakao user ID (sub) matches.
 * The app must have Kakao Login and OpenID Connect enabled and each redirect URI registered.
 */
@Component
public class KakaoWebProvider implements OAuthWebProvider {
    static final String AUTHORIZE_URL = "https://kauth.kakao.com/oauth/authorize";
    static final String TOKEN_URL = "https://kauth.kakao.com/oauth/token";

    private final RestClient http;
    private final ObjectMapper mapper;
    private final String restApiKey;
    private final String clientSecret;
    private final List<String> redirectUris;

    public KakaoWebProvider(
            RestClient.Builder http,
            ObjectMapper mapper,
            @Value("${kakao.rest-api-key:}") String restApiKey,
            @Value("${kakao.client-secret:}") String clientSecret,
            @Value("${kakao.web-redirect-uris:http://localhost:5173/oauth/kakao}") List<String> redirectUris
    ) {
        this.http = http.build();
        this.mapper = mapper;
        this.restApiKey = restApiKey;
        this.clientSecret = clientSecret;
        this.redirectUris = List.copyOf(redirectUris);
    }

    @Override
    public boolean supports(String provider) {
        return "KAKAO".equalsIgnoreCase(provider);
    }

    @Override
    public String authorizeUrl(
            String redirectUri,
            String state
    ) {
        requireConfigured();
        requireAllowed(redirectUri);
        return UriComponentsBuilder.fromUriString(AUTHORIZE_URL)
                .queryParam("response_type", "code")
                .queryParam("client_id", restApiKey)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("state", state)
                .encode()
                .build()
                .toUriString();
    }

    @Override
    public String execute(
            String code,
            String redirectUri
    ) {
        requireConfigured();
        requireAllowed(redirectUri);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "authorization_code");
        form.add("client_id", restApiKey);
        form.add("redirect_uri", redirectUri);
        form.add("code", code);
        if (!clientSecret.isBlank()) form.add("client_secret", clientSecret);
        final JsonNode token;
        try {
            token = http.post().uri(TOKEN_URL).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException exception) {
            // Kakao's error code (KOE...) says which setting is wrong; the code itself is never logged or echoed.
            throw new IllegalArgumentException("카카오 로그인에 실패했습니다: " + kakaoErrorCode(exception));
        }
        String idToken = token == null ? null : token.path("id_token").asText(null);
        if (idToken == null || idToken.isBlank()) {
            throw new OAuthSetupException("카카오 앱의 OpenID Connect가 꺼져 있어 ID 토큰을 받지 못했습니다.");
        }
        return idToken;
    }

    private void requireConfigured() {
        if (restApiKey.isBlank()) throw new OAuthSetupException("서버에 카카오 REST API 키가 설정되지 않아 카카오 로그인을 시작할 수 없습니다.");
    }

    // An unlisted redirect would let a code be sent somewhere this server does not control.
    private void requireAllowed(String redirectUri) {
        if (!redirectUris.contains(redirectUri)) {
            throw new IllegalArgumentException("허용되지 않은 로그인 복귀 주소입니다.");
        }
    }

    private String kakaoErrorCode(RestClientResponseException exception) {
        try {
            JsonNode body = mapper.readTree(exception.getResponseBodyAsString());
            return body.path("error_code").asText(body.path("error").asText("status " + exception.getStatusCode().value()));
        } catch (Exception unreadable) {
            return "status " + exception.getStatusCode().value();
        }
    }
}
