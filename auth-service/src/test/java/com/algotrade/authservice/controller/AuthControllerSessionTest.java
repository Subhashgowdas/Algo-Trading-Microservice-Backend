package com.algotrade.authservice.controller;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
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
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.AccountLockedException;
import com.algotrade.authservice.exception.ChallengeExpiredException;
import com.algotrade.authservice.exception.LoginFailedException;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.security.RefreshTokenCookies;
import com.algotrade.authservice.security.token.AccessTokenIssuer;
import com.algotrade.authservice.service.access.AccessService;
import com.algotrade.authservice.service.access.UserAccess;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.signin.SignInService;
import com.algotrade.authservice.service.signin.SignInService.ChallengeIssued;
import com.algotrade.authservice.service.signin.SignInService.SignedIn;
import com.algotrade.authservice.service.token.RefreshTokenService;
import com.algotrade.authservice.service.token.RefreshTokenService.IssuedToken;
import com.algotrade.authservice.service.twofactor.LoginChallenges.Purpose;
import com.algotrade.authservice.service.twofactor.TrustedDeviceService;
import com.algotrade.authservice.service.twofactor.TwoFactorService.Method;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;

import jakarta.servlet.http.Cookie;

/**
 * Login and its two-factor steps, logout that always works, the Secure cookie, and the error shapes
 * the sign-in screens rely on (attemptsLeft, 423 with Retry-After, CHALLENGE_EXPIRED).
 * Runs with the prod profile: the cookie and CORS settings under test are the deployed ones.
 */
@WebMvcTest(controllers = { AuthController.class, SessionController.class }, properties = {
		"JWT_PRIVATE_KEY_PATH=file:not-used-by-this-test.pem",
		"CORS_ALLOWED_ORIGINS=https://app.example.com" })
@ActiveProfiles("prod")
@ImportAutoConfiguration(AlgoTradeSecurityAutoConfiguration.class) // the real filter chain and error format
@Import({ RefreshTokenCookies.class, LoginResponses.class })
@EnableConfigurationProperties(JwtProperties.class)
class AuthControllerSessionTest {

	private static final String LOGIN_BODY = "{\"email\":\"Owner@Example.com\",\"password\":\"correct horse battery\"}";
	private static final UUID SESSION = UUID.fromString("3f2504e0-4f89-41d3-9a0c-0305e82c3301");

	@Autowired private MockMvc mockMvc;

	@MockitoBean private SignInService signIn;
	@MockitoBean private UserRepository userRepository;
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
	void wrongPasswordIsAGenericProblemWithAttemptsLeft() throws Exception {
		when(signIn.password(eq("owner@example.com"), anyString(), isNull(), anyString()))
				.thenThrow(new LoginFailedException(2));

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(status().isUnauthorized())
				.andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString("application/problem+json")))
				.andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
				.andExpect(jsonPath("$.detail").value("Invalid email or password"))
				.andExpect(jsonPath("$.attemptsLeft").value(2))
				.andExpect(jsonPath("$.requestId").isNotEmpty());
	}

	@Test
	void earlyWrongPasswordsSayNothingAboutAttempts() throws Exception {
		when(signIn.password(anyString(), anyString(), any(), anyString())).thenThrow(new LoginFailedException(null));

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.attemptsLeft").doesNotExist());
	}

	@Test
	void lockedAccountIs423WithRetryAfter() throws Exception {
		when(signIn.password(anyString(), anyString(), any(), anyString()))
				.thenThrow(new AccountLockedException(Duration.ofSeconds(892)));

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(status().isLocked())
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "892"))
				.andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"))
				.andExpect(jsonPath("$.retryAfterSeconds").value(892));
	}

	@Test
	void tooManyLoginsFromOneClientIs429() throws Exception {
		when(signIn.password(anyString(), anyString(), any(), anyString()))
				.thenThrow(new TooManyRequestsException("Too many login attempts. Try again later.", Duration.ofSeconds(90)));

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(status().isTooManyRequests())
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "90"))
				.andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
	}

	@Test
	void signedInLoginSetsASecureHttpOnlyCookie() throws Exception {
		User user = user();
		when(signIn.password(eq("owner@example.com"), eq("correct horse battery"), isNull(), anyString()))
				.thenReturn(new SignedIn(user, null));
		givenSessionFor(user);

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.next").value("app"))
				.andExpect(jsonPath("$.accessToken").value("access"))
				.andExpect(jsonPath("$.sessionId").value(SESSION.toString()))
				.andExpect(header().string(HttpHeaders.SET_COOKIE, allOf(
						containsString("refresh_token=refresh"), containsString("Secure"),
						containsString("HttpOnly"), containsString("SameSite=Strict"))));
	}

	@Test
	void loginNeedingACodeReturnsAChallengeAndNoSession() throws Exception {
		Instant expires = Instant.parse("2026-12-23T10:10:00Z");
		when(signIn.password(anyString(), anyString(), eq("trusted-token"), anyString()))
				.thenReturn(new ChallengeIssued(Purpose.VERIFY, "challenge", expires));

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"owner@example.com\",\"password\":\"pw\",\"trustToken\":\"trusted-token\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.next").value("2fa"))
				.andExpect(jsonPath("$.challengeToken").value("challenge"))
				.andExpect(jsonPath("$.accessToken").doesNotExist())
				.andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
		verify(refreshTokenService, never()).startSession(any(), any());
	}

	@Test
	void loginWithoutAnAuthenticatorWhereOneIsRequiredAsksForSetup() throws Exception {
		when(signIn.password(anyString(), anyString(), any(), anyString()))
				.thenReturn(new ChallengeIssued(Purpose.SETUP, "challenge", Instant.now()));

		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
				.andExpect(jsonPath("$.next").value("2fa-setup"));
	}

	@Test
	void correctCodeStartsTheSessionAndCanTrustTheBrowser() throws Exception {
		User user = user();
		Instant trustedUntil = Instant.parse("2027-01-22T10:00:00Z");
		when(signIn.verify(eq("challenge"), eq(Method.BACKUP_CODE), eq("ABCDE-FGHJK"), eq(true), any()))
				.thenReturn(new SignedIn(user, new TrustedDeviceService.Issued("trust", trustedUntil)));
		givenSessionFor(user);

		mockMvc.perform(post("/api/auth/login/2fa/verify").contentType(MediaType.APPLICATION_JSON)
				.content("{\"challengeToken\":\"challenge\",\"code\":\"ABCDE-FGHJK\",\"method\":\"BACKUP_CODE\",\"trustDevice\":true}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.next").value("app"))
				.andExpect(jsonPath("$.trustToken").value("trust"))
				.andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("refresh_token=refresh")));
	}

	@Test
	void expiredChallengeSaysSignInAgain() throws Exception {
		when(signIn.verify(anyString(), any(), anyString(), anyBoolean(), any())).thenThrow(new ChallengeExpiredException());

		mockMvc.perform(post("/api/auth/login/2fa/verify").contentType(MediaType.APPLICATION_JSON)
				.content("{\"challengeToken\":\"gone\",\"code\":\"123456\"}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("CHALLENGE_EXPIRED"));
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
				.delete("/api/auth/sessions/" + SESSION))
				.andExpect(status().isUnauthorized());
		verify(refreshTokenService, never()).revokeSession(org.mockito.ArgumentMatchers.anyLong(), any());
	}

	private static User user() {
		User user = User.builder().email("owner@example.com").password("hash").build();
		user.setId(7L);
		return user;
	}

	private void givenSessionFor(User user) {
		when(refreshTokenService.startSession(eq(user), any())).thenReturn(new IssuedToken(SESSION, "refresh"));
		UserAccess access = new UserAccess(List.of("ROLE_USER"), List.of("profile"));
		when(accessService.accessOf(7L)).thenReturn(access);
		when(accessTokens.issue(user, access, SESSION)).thenReturn("access");
	}
}
