package com.algotrade.authservice.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.service.jwt.JwtService;

import io.jsonwebtoken.Jwts;

/** Access tokens carry the user id, and only tokens with a user id authenticate a user. */
class AccessTokenTest {

	private static KeyPair keys;
	private static JwtService jwtService;

	@BeforeAll
	static void setUp() throws Exception {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
		generator.initialize(2048);
		keys = generator.generateKeyPair();
		jwtService = new JwtService(new JwtProperties(),
				pem("PRIVATE KEY", keys.getPrivate().getEncoded()),
				pem("PUBLIC KEY", keys.getPublic().getEncoded()));
	}

	@AfterEach
	void clearContext() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void accessTokenCarriesUserIdEmailAndRoles() {
		String token = jwtService.generateAccessToken(42L, "owner@example.com", List.of("ROLE_USER"));

		var claims = jwtService.validateToken(token).getPayload();
		assertThat(claims.getSubject()).isEqualTo("owner@example.com");
		assertThat(claims.get(JwtService.USER_ID_CLAIM, Long.class)).isEqualTo(42L);
		assertThat(claims.get(JwtService.ROLES_CLAIM, List.class)).containsExactly("ROLE_USER");
	}

	@Test
	void userTokenAuthenticates() throws Exception {
		Authentication auth = filter(jwtService.generateAccessToken(42L, "owner@example.com", List.of("ROLE_USER")));

		assertThat(auth).isNotNull();
		assertThat(auth.getName()).isEqualTo("owner@example.com");
	}

	@Test
	void tokenWithoutUserIdIsRejected() throws Exception {
		// Shape of the retired 10-year broker-service token: right key and issuer, no uid.
		String serviceToken = Jwts.builder()
				.issuer("algotrade-auth-service")
				.subject("broker-service")
				.claim("service", true)
				.issuedAt(new Date())
				.expiration(new Date(System.currentTimeMillis() + 60_000))
				.signWith(keys.getPrivate())
				.compact();

		assertThat(filter(serviceToken)).isNull();
	}

	@Test
	void tamperedTokenIsRejected() throws Exception {
		String token = jwtService.generateAccessToken(42L, "owner@example.com", List.of("ROLE_USER"));
		String tampered = token.substring(0, token.length() - 4) + "AAAA";

		assertThat(filter(tampered)).isNull();
	}

	private static Authentication filter(String token) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/users/me");
		request.addHeader("Authorization", "Bearer " + token);
		new JwtAuthenticationFilter(jwtService).doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
		return SecurityContextHolder.getContext().getAuthentication();
	}

	private static ByteArrayResource pem(String type, byte[] der) {
		String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
		String pem = "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n";
		return new ByteArrayResource(pem.getBytes(StandardCharsets.US_ASCII));
	}
}
