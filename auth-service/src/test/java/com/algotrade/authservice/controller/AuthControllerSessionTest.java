package com.algotrade.authservice.controller;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.auth.config.OtpProperties;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.security.PasswordVerifier;
import com.algotrade.authservice.security.RefreshTokenCookies;
import com.algotrade.authservice.security.token.AccessTokenIssuer;
import com.algotrade.authservice.service.access.AccessService;
import com.algotrade.authservice.service.access.UserAccess;
import com.algotrade.authservice.service.otp.OtpService;
import com.algotrade.authservice.service.password.PasswordStrengthService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.token.RefreshTokenService;
import com.algotrade.authservice.service.token.RefreshTokenService.IssuedToken;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;

import org.springframework.test.context.ActiveProfiles;

import jakarta.servlet.http.Cookie;

/**
 * Auth review H1, H3, H4: login protection, logout that always works, Secure cookie.
 * Runs with the prod profile: the cookie and CORS settings under test are the deployed ones.
 */
@WebMvcTest(controllers = { AuthController.class, SessionController.class }, properties = {
		"JWT_PRIVATE_KEY_PATH=file:not-used-by-this-test.pem",
		"CORS_ALLOWED_ORIGINS=https://app.example.com" })
@ActiveProfiles("prod")
@ImportAutoConfiguration(AlgoTradeSecurityAutoConfiguration.class) // the real filter chain and error format
@Import(RefreshTokenCookies.class)
@EnableConfigurationProperties({JwtProperties.class, OtpProperties.class})
class AuthControllerSessionTest {

	private static final String LOGIN_BODY = "{\"email\":\"owner@example.com\",\"password\":\"correct horse battery\"}";

	@Autowired private MockMvc mockMvc;

	@MockitoBean private OtpService otpService;
	@MockitoBean private UserRepository userRepository;
	@MockitoBean private PasswordEncoder passwordEncoder;
	@MockitoBean private PasswordVerifier passwordVerifier;
	@MockitoBean private PasswordStrengthService passwordStrengthService;
	@MockitoBean private AccessTokenIssuer accessTokens;
	@MockitoBean private JwtDecoder jwtDecoder; // these endpoints are public
	@MockitoBean private RefreshTokenService refreshTokenService;
	@MockitoBean private AbuseProtectionService abuseProtection;
	@MockitoBean private AccessService accessService;

	@Test
	void logoutWorksWithoutAnyTokenAndClearsTheCookie() throws Exception {
		mockMvc.perform(post("/api/auth/logout"))
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.SET_COOKIE,
						allOf(containsString("refresh_token=;"), containsString("Max-Age=0"))));
	}

	@Test
	void logoutWithStaleCookieStillSucceeds() throws Exception {
		mockMvc.perform(post("/api/auth/logout").cookie(new Cookie("refresh_token", "stale")))
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

		verify(refreshTokenService).revokeIfActive("stale");
	}

	@Test
	void unknownEmailStillPaysForAPasswordCheck() throws Exception {
		when(userRepository.findByEmail("owner@example.com")).thenReturn(Optional.empty());

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(status().isUnauthorized())
				.andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString("application/problem+json")))
				.andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
				.andExpect(jsonPath("$.detail").value("Invalid email or password"))
				.andExpect(jsonPath("$.message").value("Invalid email or password"))
				.andExpect(jsonPath("$.requestId").isNotEmpty());

		verify(passwordVerifier).matches(eq("correct horse battery"), isNull());
		verify(abuseProtection).recordLoginFailure("owner@example.com", "127.0.0.1");
	}

	@Test
	void lockedOutLoginReturns429WithRetryAfter() throws Exception {
		doThrow(new TooManyRequestsException("Too many failed attempts. Try again later.", Duration.ofSeconds(90)))
				.when(abuseProtection).checkLoginAllowed(anyString(), anyString());

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(status().isTooManyRequests())
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "90"))
				.andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
				.andExpect(jsonPath("$.retryAfterSeconds").value(90));

		verify(passwordVerifier, never()).matches(anyString(), any());
	}

	@Test
	void successfulLoginSetsASecureHttpOnlyCookie() throws Exception {
		User user = User.builder().email("owner@example.com").password("hash").build();
		user.setId(7L);
		when(userRepository.findByEmail("owner@example.com")).thenReturn(Optional.of(user));
		when(passwordVerifier.matches("correct horse battery", "hash")).thenReturn(true);
		UUID session = UUID.fromString("3f2504e0-4f89-41d3-9a0c-0305e82c3301");
		when(refreshTokenService.startSession(eq(user), any())).thenReturn(new IssuedToken(session, "refresh"));
		UserAccess access = new UserAccess(List.of("ROLE_USER"), List.of("profile"));
		when(accessService.accessOf(7L)).thenReturn(access);
		when(accessTokens.issue(user, access, session)).thenReturn("access");

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.accessToken").value("access"))
				.andExpect(jsonPath("$.sessionId").value("3f2504e0-4f89-41d3-9a0c-0305e82c3301"))
				.andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(
						containsString("refresh_token=refresh"), containsString("Secure"),
						containsString("HttpOnly"), containsString("SameSite=Strict"))));

		verify(abuseProtection).recordLoginSuccess("owner@example.com", "127.0.0.1");
	}

	@Test
	void refreshWithRejectedTokenReturns401AndClearsCookie() throws Exception {
		when(refreshTokenService.rotate(eq("old"), any())).thenReturn(Optional.empty());

		mockMvc.perform(post("/api/auth/refresh").cookie(new Cookie("refresh_token", "old")))
				.andExpect(status().isUnauthorized())
				.andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
	}

	@Test
	void refreshWithoutCookieReturns401() throws Exception {
		mockMvc.perform(post("/api/auth/refresh"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
	}

	@Test
	void logoutEverywhereNeedsAnAccessToken() throws Exception {
		mockMvc.perform(post("/api/auth/logout-all"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
		verify(refreshTokenService, never()).revokeAllUserTokens(any(), any());
	}

	@Test
	void sessionListAndEndSessionNeedAnAccessToken() throws Exception {
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/auth/sessions"))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
				.delete("/api/auth/sessions/3f2504e0-4f89-41d3-9a0c-0305e82c3301"))
				.andExpect(status().isUnauthorized());
		verify(refreshTokenService, never()).revokeSession(org.mockito.ArgumentMatchers.anyLong(), any());
	}

	@Test
	void registeringTheEmailOfABlockedAccountIsAConflictNotAServerError() throws Exception {
		when(userRepository.existsByEmailInAnyStatus("blocked@example.com")).thenReturn(true);

		mockMvc.perform(post("/api/auth/register/initiate").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"Blocked@Example.com\"}"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("EMAIL_ALREADY_REGISTERED"));
		verify(otpService, never()).sendOtp(anyString());
	}
}
