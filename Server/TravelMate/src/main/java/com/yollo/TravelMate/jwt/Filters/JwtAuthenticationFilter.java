package com.yollo.TravelMate.jwt.Filters;

import java.io.IOException;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yollo.TravelMate.domain.user.service.UserService;
import com.yollo.TravelMate.exceptions.errorCodes.ErrorResponse;
import com.yollo.TravelMate.jwt.JwtTokenProvider;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;

import org.apache.juli.logging.LogFactory;
import org.slf4j.*;

@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter{

	

	private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

	private final JwtTokenProvider tokenProvider ;
	private final UserService userService;
	
	
	public Authentication getAuthentication(String token) {

		// UserDetails를 가져와서 시큐리티 인증 객체 생성
		UserDetails user = userService.loadUserByUsername(tokenProvider.getUIdFromToken(token));
		/* 1. 필터에서 토큰 생성 시 user(UserDetails)를 첫 번째 인자(principal)로 지정 */
		return new UsernamePasswordAuthenticationToken(user, "", user.getAuthorities());
		} 

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) throws ServletException {
		
		//preFlight도 이 필터는 통과 시켜줘야함(cors터짐)
		if ("OPTIONS".equals(request.getMethod())) {
	        return true; 
	    }
		String path = request.getRequestURI();
	    return 
	    	   path.equals("/swagger-ui/**")|| 
	    	   path.equals("/v3/api-docs/**")|| 
	    	   path.equals("/swagger-ui.html")||
	    	   path.equals("/api/auth/login") || 
	    	   path.equals("/api/auth/login/oauth")||
	           path.equals("/api/auth/refresh") || 
	           path.equals("/api/users/signup") || 
	           path.equals("/api/users/signup/oauth") || 
	           path.equals("/api/users/checkUserId") || 
	           path.equals("/api/users/checkNickname") ||
	           path.startsWith("/ws-stomp") || 
	           //Socket 통신을 위해서는 3way handshake 필요함 stomp 연결시도는
	           //http request가 아니므로 여기서 뚫어주고 뒤에서 토큰 받도록해서 stomp 소켓이랑 해서 연결 시도 
	           path.equals("/error");
	}
	
	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
			throws ServletException, IOException {
		
	    String token = tokenProvider.resolveToken(request);
	    try {
	        if (token != null && tokenProvider.validateToken(token)) {
	            // AuthorizationFilter가 허용하고 @AuthenticationPrincipal로 사용자를 받을 수 있게 인증 객체를 보관한다.
	            SecurityContextHolder.getContext().setAuthentication(getAuthentication(token));
	        }
	    } catch (Exception e) {
	        // 토큰과 예외 문구(토큰 일부가 들어갈 수 있다)는 남기지 않는다.
	        log.warn("토큰 인증 실패: {}", e.getClass().getSimpleName());
	    }

	    filterChain.doFilter(request, response);
	}

	
	
	
}
