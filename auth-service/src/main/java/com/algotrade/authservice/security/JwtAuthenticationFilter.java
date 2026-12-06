package com.algotrade.authservice.security;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import com.algotrade.authservice.service.jwt.JwtService;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Authenticates end-user requests from a Bearer access token.
 *
 * <p>An invalid or missing token leaves the request unauthenticated; the authorization
 * rules in {@link SecurityConfig} then decide whether it may proceed. Only tokens that
 * carry a user id ({@code uid}) are accepted as a user identity.
 *
 * <p>Deliberately not a Spring bean, so Spring Boot does not also register it as a plain
 * servlet filter outside Spring Security.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);
	private static final String BEARER_PREFIX = "Bearer ";

	private final JwtService jwtService;

	public JwtAuthenticationFilter(JwtService jwtService) {
		this.jwtService = jwtService;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {

		String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
			filterChain.doFilter(request, response);
			return;
		}

		try {
			Claims claims = jwtService.validateToken(authHeader.substring(BEARER_PREFIX.length())).getPayload();

			// Only user access tokens carry a numeric uid; anything else (such as a retired
			// service token) is not a user identity.
			if (!(claims.get(JwtService.USER_ID_CLAIM) instanceof Number)) {
				log.warn("Rejected token without a user id on {}", request.getRequestURI());
				filterChain.doFilter(request, response);
				return;
			}

			List<SimpleGrantedAuthority> authorities = Optional.ofNullable(claims.get(JwtService.ROLES_CLAIM, List.class))
					.orElse(Collections.emptyList())
					.stream()
					.filter(String.class::isInstance)
					.map(role -> new SimpleGrantedAuthority((String) role))
					.toList();

			UsernamePasswordAuthenticationToken authentication =
					new UsernamePasswordAuthenticationToken(claims.getSubject(), null, authorities);
			authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
			SecurityContextHolder.getContext().setAuthentication(authentication);

		} catch (JwtException | IllegalArgumentException ex) {
			log.warn("Invalid JWT token: {}", ex.getMessage());
		}

		filterChain.doFilter(request, response);
	}
}
