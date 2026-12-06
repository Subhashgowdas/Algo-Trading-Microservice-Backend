package com.algotrade.authservice.controller;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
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
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.auth.config.OtpProperties;
import com.algotrade.authservice.entiry.User;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.security.PasswordVerifier;
import com.algotrade.authservice.security.RefreshTokenCookies;
import com.algotrade.authservice.security.SecurityConfig;
import com.algotrade.authservice.service.jwt.JwtService;
import com.algotrade.authservice.service.otp.OtpService;
import com.algotrade.authservice.service.password.PasswordStrengthService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.token.RefreshTokenService;

import jakarta.servlet.http.Cookie;

/** Auth review H1, H3, H4: login protection, logout that always works, Secure cookie. */
@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class, RefreshTokenCookies.class})
@EnableConfigurationProperties({JwtProperties.class, OtpProperties.class})
class AuthControllerSessionTest {

	private static final String LOGIN_BODY = "{\"email\":\"owner@example.com\",\"password\":\"correct horse battery\"}";

	@Autowired private MockMvc mockMvc;

	@MockitoBean private OtpService otpService;
	@MockitoBean private UserRepository userRepository;
	@MockitoBean private PasswordEncoder passwordEncoder;
	@MockitoBean private PasswordVerifier passwordVerifier;
	@MockitoBean private PasswordStrengthService passwordStrengthService;
	@MockitoBean private JwtService jwtService;
	@MockitoBean private RefreshTokenService refreshTokenService;
	@MockitoBean private AbuseProtectionService abuseProtection;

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
				.andExpect(jsonPath("$.message").value("Invalid email or password"));

		verify(passwordVerifier).matches(eq("correct horse battery"), isNull());
		verify(abuseProtection).recordLoginFailure("owner@example.com");
	}

	@Test
	void lockedOutLoginReturns429WithRetryAfter() throws Exception {
		doThrow(new TooManyRequestsException("Too many failed attempts. Try again later.", Duration.ofSeconds(90)))
				.when(abuseProtection).checkLoginAllowed(anyString(), anyString());

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(status().isTooManyRequests())
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "90"));

		verify(passwordVerifier, never()).matches(anyString(), any());
	}

	@Test
	void successfulLoginSetsASecureHttpOnlyCookie() throws Exception {
		User user = User.builder().email("owner@example.com").password("hash").role("ROLE_USER").build();
		user.setId(7L);
		when(userRepository.findByEmail("owner@example.com")).thenReturn(Optional.of(user));
		when(passwordVerifier.matches("correct horse battery", "hash")).thenReturn(true);
		when(jwtService.generateAccessToken(anyLong(), anyString(), any())).thenReturn("access");
		when(refreshTokenService.createRefreshToken(user)).thenReturn("refresh");

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.accessToken").value("access"))
				.andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(
						containsString("refresh_token=refresh"), containsString("Secure"),
						containsString("HttpOnly"), containsString("SameSite=Strict"))));

		verify(abuseProtection).recordLoginSuccess("owner@example.com");
	}

	@Test
	void refreshWithRejectedTokenReturns401AndClearsCookie() throws Exception {
		when(refreshTokenService.rotate("old")).thenReturn(Optional.empty());

		mockMvc.perform(post("/api/auth/refresh").cookie(new Cookie("refresh_token", "old")))
				.andExpect(status().isUnauthorized())
				.andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
	}

	@Test
	void refreshWithoutCookieReturns401() throws Exception {
		mockMvc.perform(post("/api/auth/refresh"))
				.andExpect(status().isUnauthorized());
	}
}
