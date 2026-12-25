package com.yollo.TravelMate.domain.auth.service;

import java.util.List;
import java.util.Optional;
import com.yollo.TravelMate.domain.auth.dto.internal.UserInfo;
import com.yollo.TravelMate.domain.auth.dto.request.AuthRequestDto;
import com.yollo.TravelMate.domain.auth.oauth.base.OAuthWebProvider;
import com.yollo.TravelMate.domain.user.entity.User;
import com.yollo.TravelMate.domain.user.repository.UserRepository;
import com.yollo.TravelMate.jwt.JwtTokenProvider;
import com.yollo.TravelMate.redis.RedisService;
import com.yollo.TravelMate.util.managers.OauthManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuthServiceWebOAuthTest {
    private static final String REDIRECT = "http://localhost:5173/oauth/kakao";
    private final OauthManager oauth = mock(OauthManager.class);
    private final UserRepository users = mock(UserRepository.class);
    private final JwtTokenProvider tokens = mock(JwtTokenProvider.class);
    private final RedisService redis = mock(RedisService.class);
    private final OAuthWebProvider kakao = mock(OAuthWebProvider.class);
    private AuthServiceImpl service;

    @BeforeEach
    void setUp() {
        when(kakao.supports("KAKAO")).thenReturn(true);
        when(kakao.execute("the-code", REDIRECT)).thenReturn("id-token-from-kakao");
        when(oauth.getUserInfo("KAKAO", "id-token-from-kakao")).thenReturn(new UserInfo("KAKAO", "4242", "a@b.c", null));
        service = new AuthServiceImpl(oauth, users, tokens, mock(PasswordEncoder.class), redis, List.of(kakao));
    }

    // The same Kakao user (sub 4242) Android signed up is found, so the web lands in that account.
    @Test
    void aKakaoUserAndroidAlreadyKnowsIsLoggedInWithARefreshSession() {
        var user = User.builder().uid("uid-1").provider("KAKAO").providerId("4242").role("ROLE_USER").nickname("리리팬").build();
        when(users.findByProviderAndProviderId("KAKAO", "4242")).thenReturn(Optional.of(user));
        when(tokens.createAccessToken("uid-1", "ROLE_USER")).thenReturn("access");
        when(tokens.createRefreshToken("uid-1", "ROLE_USER")).thenReturn("refresh");
        when(tokens.getRemainingTtlSeconds("refresh")).thenReturn(600L);
        var result = service.oauthWebLogin(new AuthRequestDto.WebSocialLogin("kakao", "the-code", REDIRECT));
        assertFalse(result.newUser());
        assertEquals("access", result.login().getAccessToken());
        assertSame(user, result.login().getUser());
        verify(redis).saveRefreshToken("uid-1", "refresh", 600L);
    }

    @Test
    void aFirstKakaoLoginGetsTheTempTokenForTheNicknameStep() {
        when(users.findByProviderAndProviderId("KAKAO", "4242")).thenReturn(Optional.empty());
        when(tokens.createTempToken("4242", "KAKAO", "a@b.c")).thenReturn("temp");
        var result = service.oauthWebLogin(new AuthRequestDto.WebSocialLogin("KAKAO", "the-code", REDIRECT));
        assertTrue(result.newUser());
        assertEquals("temp", result.tempToken());
        verify(redis, never()).saveRefreshToken(anyString(), anyString(), anyLong());
    }

    @Test
    void aProviderWithoutWebLoginIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> service.oauthWebLogin(new AuthRequestDto.WebSocialLogin("NAVER", "c", REDIRECT)));
    }
}
