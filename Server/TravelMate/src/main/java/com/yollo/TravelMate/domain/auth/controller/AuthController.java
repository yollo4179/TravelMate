package com.yollo.TravelMate.domain.auth.controller;



import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import com.yollo.TravelMate.cookies.CookieUtil;
import com.yollo.TravelMate.domain.auth.service.AuthService;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.yollo.TravelMate.domain.auth.dto.internal.AuthLoginResultDto;
import com.yollo.TravelMate.domain.auth.dto.internal.AuthResultDto;
import com.yollo.TravelMate.domain.auth.dto.internal.WebOAuthResult;
import com.yollo.TravelMate.domain.auth.dto.request.AuthRequestDto;
import com.yollo.TravelMate.domain.auth.dto.response.AuthResponseDto;
import com.yollo.TravelMate.domain.auth.dto.response.TokenResponseDto;
import com.yollo.TravelMate.domain.user.dto.request.UserRequestDto;
import com.yollo.TravelMate.domain.user.entity.User;
import com.yollo.TravelMate.domain.user.service.UserService;
import com.yollo.TravelMate.domain.user.service.UserServiceImpl;
import com.yollo.TravelMate.exceptions.cumtom.ErrorCodeException;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorCode;
import com.yollo.TravelMate.jwt.JwtTokenProvider;
import com.yollo.TravelMate.redis.RedisService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {
	private final AuthService authService;
    private final CookieUtil cookieUtil ;
    private final JwtTokenProvider tokenProvider;
    private final RedisService redisService;
    private final UserService userService;
    
	private static final Logger log = LoggerFactory.getLogger(AuthController.class);
    
	
	@PostMapping("/login/oauth")
    public ResponseEntity<?> loginOauth(@RequestBody @Valid AuthRequestDto.SocialLogin loginDto){
    	
		
	    AuthResponseDto.MobileLogin loginResult = authService.oauthLogin(loginDto);
	    log.debug("loginDto:${}",loginDto);
	    
	    if (loginResult.isNewUser()) {
	        return ResponseEntity.ok(loginResult); //바디로 보낼게 
	    }
	    
	    
	    HttpHeaders headers = new HttpHeaders();
	    //headers.add("Authorization", "Bearer " + refreshToken); 안드로이드는 굳이 해더로 httpOnly 옵션 필요 없다. 
	    // ResponseCookie cookie = ResponseCookie.from("refreshToken", refreshToken)
	    //         .httpOnly(true)
	    //         .secure(true)
	    //         .path("/")
	    //         .build();
	    // headers.add(HttpHeaders.SET_COOKIE, cookie.toString());

	    //  헤더와 바디(DTO)를 합쳐서 최종 응답!
	    return ResponseEntity.ok()
	            .headers(headers)
	            .body(loginResult);
    }
	
	
	@PostMapping("/login")
    public ResponseEntity<TokenResponseDto> login(@RequestBody @Valid AuthRequestDto.LocalLogin loginDto) {
  	
    	AuthLoginResultDto result = authService.login(loginDto);
    		ResponseCookie rtCookie = cookieUtil.createRefreshTokenCookie(
                    result.getRefreshToken(), 
                    result.getRtTtlSeconds()
            );
    		TokenResponseDto bodyDto = loginBody(result);
            
    		/*쿠키에 리프레시랑 엑세스 박습니다.*/
    		return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, rtCookie.toString())  //헤더에슨 httpOnly옵션으로 리프레시토큰
                    .body(bodyDto);
    }
    /** The provider's login page for the web; the browser comes back to redirectUri with a code and this state. */
    @GetMapping("/oauth/{provider}/authorize-url")
    public ResponseEntity<Map<String, String>> oauthAuthorizeUrl(
            @PathVariable String provider,
            @RequestParam String redirectUri,
            @RequestParam String state
    ) {
        return ResponseEntity.ok(Map.of("url", authService.oauthAuthorizeUrl(provider, redirectUri, state)));
    }

    /** Web social login: same accounts as Android, same refresh cookie and body as a local login. */
    @PostMapping("/login/oauth/web")
    public ResponseEntity<AuthResponseDto.WebOAuthLogin> loginOauthWeb(
            @RequestBody @Valid AuthRequestDto.WebSocialLogin loginDto
    ) {
        WebOAuthResult result = authService.oauthWebLogin(loginDto);
        if (result.newUser()) return ResponseEntity.ok(new AuthResponseDto.WebOAuthLogin(true, result.tempToken(), null));
        return loggedIn(result.login());
    }

    /** The nickname step for a first web social login; the temp token comes from loginOauthWeb. */
    @PostMapping("/signup/oauth/web")
    public ResponseEntity<AuthResponseDto.WebOAuthLogin> signupOauthWeb(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String bearerToken,
            @RequestBody @Valid AuthRequestDto.OAuthSignup signupDto
    ) {
        if (bearerToken == null || !bearerToken.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return loggedIn(userService.signupOauth(bearerToken.substring(7), signupDto));
    }

    private ResponseEntity<AuthResponseDto.WebOAuthLogin> loggedIn(AuthLoginResultDto result) {
        ResponseCookie rtCookie = cookieUtil.createRefreshTokenCookie(result.getRefreshToken(), result.getRtTtlSeconds());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, rtCookie.toString())
                .body(new AuthResponseDto.WebOAuthLogin(false, null, loginBody(result)));
    }

    private static TokenResponseDto loginBody(AuthLoginResultDto result) {
        User user = result.getUser();
        return TokenResponseDto.builder()
                .accessToken(result.getAccessToken())
                .uid(user.getUid())
                .nickname(user.getNickname())
                .profileImgUrl(user.getProfileImgUrl())
                .role(user.getRole())
                .email(user.getEmail())
                .build();
    }

    @PostMapping("/logout")
    public ResponseEntity<String> logout(
    		@RequestHeader(value = "Authorization", required = false) String bearerToken
    	){
    	
    	log.debug("ddd");
    	if (bearerToken == null) {
            return ResponseEntity.ok("이미 로그아웃된 상태입니다."); 
        }
    	
    	
    	String accessToken = bearerToken.startsWith("Bearer ") 
                ? bearerToken.substring(7) 
                : bearerToken;
    	
    	authService.logout(accessToken); 
        
        ResponseCookie emptyCookie = cookieUtil.createEmptyCookie();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, emptyCookie.toString())
                .body("성공적으로 로그아웃 되었습니다.");
    }
    @PostMapping("/refresh")
    public ResponseEntity<TokenResponseDto> refresh(
            @CookieValue(value = "refreshToken"/*, required = true*/) String refreshToken) {
        
    	/* 쿠키(Cookie) 중 이름(키)이 refreshToken인 값을 찾아 메서드의 변수에 자동으로 넣어줌 httpOnly라도 클라에서 옵션 지정하면 넘겨 줌 */
    	/* + 리프레시 토큰 레디스 검증 or throw*/
    	AuthResultDto result = authService.refresh(refreshToken);

        // 새 토큰으로 쿠키 덮어쓰기
        ResponseCookie rtCookie = cookieUtil.createRefreshTokenCookie(
                result.getRefreshToken(), 
                result.getRtTtlSeconds()
        );

        TokenResponseDto bodyDto = TokenResponseDto.builder()
                .accessToken(result.getAccessToken())
                .build();

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, rtCookie.toString())
                .body(bodyDto);
    }
}
