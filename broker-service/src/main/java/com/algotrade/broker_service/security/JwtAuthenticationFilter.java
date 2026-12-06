package com.algotrade.broker_service.security;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Authenticates requests from an auth-service access token (RS256, verified with the public key).
 * <p>
 * Only tokens carrying a numeric {@code uid} claim identify a user; the principal is an
 * {@link AuthenticatedUser}. Any other token (expired, wrong issuer, tampered, or a retired
 * service token without {@code uid}) leaves the request unauthenticated, and
 * {@link com.algotrade.broker_service.security.config.SecurityConfig} answers 401.
 * <p>
 * Deliberately not a Spring bean, so Spring Boot does not also register it as a plain
 * servlet filter outside Spring Security.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);
	private static final String BEARER_PREFIX = "Bearer ";

	public static final String USER_ID_CLAIM = "uid";
	public static final String ROLES_CLAIM = "roles";

	private final PublicKey publicKey;
	private final String issuer;

	public JwtAuthenticationFilter(PublicKey publicKey, String issuer) {
		this.publicKey = publicKey;
		this.issuer = issuer;
	}

	/** Reads an X.509 (SubjectPublicKeyInfo) RSA public key in PEM form. */
	public static PublicKey loadPublicKey(Resource resource) {
		try (InputStream in = resource.getInputStream()) {
			String pem = new String(in.readAllBytes(), StandardCharsets.UTF_8)
					.replace("-----BEGIN PUBLIC KEY-----", "")
					.replace("-----END PUBLIC KEY-----", "")
					.replaceAll("\\s", "");
			return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(pem)));
		} catch (Exception ex) {
			throw new IllegalStateException("Cannot load the JWT public key from " + resource.getDescription(), ex);
		}
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {

		String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (authHeader != null && authHeader.startsWith(BEARER_PREFIX)) {
			authenticate(authHeader.substring(BEARER_PREFIX.length()).trim(), request);
		}
		filterChain.doFilter(request, response);
	}

	private void authenticate(String token, HttpServletRequest request) {
		try {
			Claims claims = Jwts.parser()
					.verifyWith(publicKey)
					.requireIssuer(issuer)
					.build()
					.parseSignedClaims(token)
					.getPayload();

			if (!(claims.get(USER_ID_CLAIM) instanceof Number uid) || uid.longValue() <= 0) {
				log.warn("Rejected token without a user id on {}", request.getRequestURI());
				return;
			}

			List<SimpleGrantedAuthority> authorities = Optional.ofNullable(claims.get(ROLES_CLAIM, List.class))
					.orElse(Collections.emptyList())
					.stream()
					.filter(String.class::isInstance)
					.map(role -> new SimpleGrantedAuthority((String) role))
					.toList();

			var principal = new AuthenticatedUser(uid.longValue(), claims.getSubject());
			var authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, authorities);
			authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
			SecurityContextHolder.getContext().setAuthentication(authentication);

		} catch (JwtException | IllegalArgumentException ex) {
			log.warn("Invalid access token on {}: {}", request.getRequestURI(), ex.getMessage());
		}
	}
}
