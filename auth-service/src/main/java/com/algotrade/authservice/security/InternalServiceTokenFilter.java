package com.algotrade.authservice.security;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import com.algotrade.authservice.service.jwt.JwtService;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Authenticates service-to-service calls on {@code /api/internal/**}.
 *
 * <p>Only registered in the internal security chain (see {@link SecurityConfig}), so it
 * needs no path check. Every rejection ends the request: the filter chain is never
 * continued after an error response.
 *
 * <p>Deliberately not a Spring bean: a {@code Filter} bean would also be auto-registered
 * by Spring Boot as a plain servlet filter and run outside Spring Security.
 */
public class InternalServiceTokenFilter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(InternalServiceTokenFilter.class);
	private static final String BEARER_PREFIX = "Bearer ";

	private final JwtService jwtService;
	private final Set<String> allowedServices;

	public InternalServiceTokenFilter(JwtService jwtService, Set<String> allowedServices) {
		this.jwtService = jwtService;
		this.allowedServices = Set.copyOf(allowedServices);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {

		String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
			SecurityErrorResponder.write(response, HttpStatus.UNAUTHORIZED, "Missing service token");
			return;
		}

		Claims claims;
		try {
			claims = jwtService.validateToken(authHeader.substring(BEARER_PREFIX.length())).getPayload();
		} catch (JwtException | IllegalArgumentException ex) {
			log.warn("Rejected internal call to {}: invalid service token ({})",
					request.getRequestURI(), ex.getClass().getSimpleName());
			SecurityErrorResponder.write(response, HttpStatus.UNAUTHORIZED, "Invalid service token");
			return;
		}

		boolean isServiceToken = Boolean.TRUE.equals(claims.get(JwtService.SERVICE_CLAIM, Boolean.class));
		if (!isServiceToken || !allowedServices.contains(claims.getSubject())) {
			log.warn("Rejected internal call to {}: token is not an allowed service token",
					request.getRequestURI());
			SecurityErrorResponder.write(response, HttpStatus.FORBIDDEN, "Service not allowed");
			return;
		}

		UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
				claims.getSubject(), null, List.of(new SimpleGrantedAuthority("ROLE_INTERNAL")));
		SecurityContextHolder.getContext().setAuthentication(authentication);

		filterChain.doFilter(request, response);
	}
}
