package com.yollo.TravelMate.domain.auth.oauth.derived;

import java.util.List;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.auth.oauth.base.OAuthSetupException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class KakaoWebProviderTest {
    private static final String REDIRECT = "http://localhost:5173/oauth/kakao";
    private final RestClient.Builder http = RestClient.builder();
    private final MockRestServiceServer kakao = MockRestServiceServer.bindTo(http).build();

    private KakaoWebProvider provider(String restApiKey, String clientSecret) {
        return new KakaoWebProvider(http, new ObjectMapper(), restApiKey, clientSecret, List.of(REDIRECT));
    }

    @Test
    void theLoginPageCarriesTheAppKeyTheReturnAddressAndTheState() {
        String url = provider("rest-key", "").authorizeUrl(REDIRECT, "state-1");
        assertTrue(url.startsWith(KakaoWebProvider.AUTHORIZE_URL + "?response_type=code"));
        assertTrue(url.contains("client_id=rest-key"));
        assertTrue(url.contains("redirect_uri=http://localhost:5173/oauth/kakao"));
        assertTrue(url.contains("state=state-1"));
    }

    // A code sent to an address this server does not control could be used by someone else.
    @Test
    void anUnlistedReturnAddressIsRefused() {
        var kakaoProvider = provider("rest-key", "");
        assertThrows(IllegalArgumentException.class, () -> kakaoProvider.authorizeUrl("https://evil.example/cb", "s"));
        assertThrows(IllegalArgumentException.class, () -> kakaoProvider.execute("code", "https://evil.example/cb"));
    }

    @Test
    void theCodeIsExchangedAtKakaoForItsIdToken() {
        kakao.expect(requestTo(KakaoWebProvider.TOKEN_URL)).andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().formDataContains(java.util.Map.of(
                        "grant_type", "authorization_code", "client_id", "rest-key", "code", "the-code",
                        "redirect_uri", REDIRECT, "client_secret", "secret")))
                .andRespond(withSuccess("{\"access_token\":\"a\",\"id_token\":\"header.payload.signature\"}",
                        MediaType.APPLICATION_JSON));
        assertEquals("header.payload.signature", provider("rest-key", "secret").execute("the-code", REDIRECT));
        kakao.verify();
    }

    @Test
    void kakaosErrorCodeTellsWhichSettingIsWrong() {
        kakao.expect(requestTo(KakaoWebProvider.TOKEN_URL)).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"invalid_grant\",\"error_code\":\"KOE320\",\"error_description\":\"authorization code not found\"}"));
        var failure = assertThrows(IllegalArgumentException.class, () -> provider("rest-key", "").execute("bad", REDIRECT));
        assertTrue(failure.getMessage().contains("KOE320"));
        assertFalse(failure.getMessage().contains("bad"), "the code itself is not echoed");
    }

    @Test
    void withoutOpenIdConnectThereIsNoIdTokenAndTheReasonIsSaid() {
        kakao.expect(requestTo(KakaoWebProvider.TOKEN_URL))
                .andRespond(withSuccess("{\"access_token\":\"a\"}", MediaType.APPLICATION_JSON));
        var failure = assertThrows(OAuthSetupException.class, () -> provider("rest-key", "").execute("code", REDIRECT));
        assertTrue(failure.getMessage().contains("OpenID Connect"));
    }

    @Test
    void aMissingRestKeyIsReportedBeforeAnyCall() {
        assertThrows(OAuthSetupException.class, () -> provider("", "").authorizeUrl(REDIRECT, "s"));
    }
}
