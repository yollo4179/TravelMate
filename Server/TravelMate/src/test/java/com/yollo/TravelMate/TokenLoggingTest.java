package com.yollo.TravelMate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import com.yollo.TravelMate.config.FilterChannelInterceptor;
import com.yollo.TravelMate.domain.auth.service.AuthServiceImpl;
import com.yollo.TravelMate.domain.user.entity.User;
import com.yollo.TravelMate.domain.user.repository.UserRepository;
import com.yollo.TravelMate.domain.user.service.UserService;
import com.yollo.TravelMate.jwt.JwtTokenProvider;
import com.yollo.TravelMate.jwt.Filters.JwtAuthenticationFilter;
import com.yollo.TravelMate.redis.RedisService;
import com.yollo.TravelMate.util.managers.OauthManager;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;

/** 로그를 본 사람이 토큰을 그대로 쓸 수 있으므로, 통과한 토큰도 거절한 토큰도 로그와 콘솔에 나오면 안 된다. */
@ExtendWith(OutputCaptureExtension.class)
class TokenLoggingTest {

    private final Logger ours = (Logger) LoggerFactory.getLogger("com.yollo");
    private final Level before = ours.getLevel();
    private final JwtTokenProvider tokens = new JwtTokenProvider();
    private final UserService users = mock(UserService.class);

    @BeforeEach
    void setUp() {
        ours.setLevel(Level.TRACE);
        ReflectionTestUtils.setField(tokens, "secretKey", "test-only-signing-secret-that-is-long-enough-123");
        ReflectionTestUtils.setField(tokens, "ACCESS_TOKEN_VALID_MS", 60_000L);
        ReflectionTestUtils.setField(tokens, "REFRESH_TOKEN_VALID_MS", 60_000L);
        ReflectionTestUtils.invokeMethod(tokens, "init");
        when(users.loadUserByUsername(anyString())).thenReturn(mock(User.class));
    }

    @AfterEach
    void restore() {
        ours.setLevel(before);
        SecurityContextHolder.clearContext();
    }

    @Test
    void neitherAcceptedNorRejectedTokensReachTheLog(CapturedOutput output) throws Exception {
        String accepted = tokens.createAccessToken("uid-1", "ROLE_USER");
        String refresh = tokens.createRefreshToken("uid-1", "ROLE_USER");
        String rejected = accepted.substring(0, accepted.length() - 4) + "AAAA";
        var auth = new AuthServiceImpl(mock(OauthManager.class), mock(UserRepository.class), tokens, mock(PasswordEncoder.class), mock(RedisService.class), List.of());

        for (String token : List.of(accepted, rejected, "eyJmYWtlIjoxfQ.broken")) {
            var request = new MockHttpServletRequest("GET", "/api/v1/recommendation-jobs/1");
            request.addHeader("Authorization", "Bearer " + token);
            new JwtAuthenticationFilter(tokens, users).doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
            var headers = StompHeaderAccessor.create(StompCommand.CONNECT);
            headers.setNativeHeader("Authorization", "Bearer " + token);
            headers.setLeaveMutable(true);
            new FilterChannelInterceptor(tokens, users).preSend(MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders()), null);
            tokens.getRemainingTtlSeconds(token);
        }
        try {
            auth.refresh(refresh);
        } catch (RuntimeException userIsMissing) {
            // 사용자를 찾기 전에 토큰을 적던 로그가 있었다.
        }

        assertThat(output.getAll()).contains("토큰 인증 실패").contains("JWT Token Verification Failed");
        // 앞부분은 모든 토큰이 같으므로 내용과 서명 조각으로 찾는다.
        Stream.of(accepted, refresh, rejected).flatMap(token -> Stream.of(token.split("\\.")).skip(1))
                .forEach(part -> assertThat(output.getAll()).doesNotContain(part));
        assertThat(output.getAll()).doesNotContain("eyJmYWtlIjoxfQ");
    }
}
