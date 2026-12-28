package com.algotrade.security.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.dao.UncategorizedDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.security.AuthenticatedUser;
import com.algotrade.security.AuthorizationRules;
import com.algotrade.security.CurrentUser;
import com.algotrade.security.TestTokens;
import com.algotrade.security.token.AccessTokenDecoders;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

/** The starter in a real Spring Boot app: filter chain, errors, request ids and CORS. */
@SpringBootTest(properties = {
		"algotrade.security.jwt.issuer=" + TestTokens.ISSUER,
		"algotrade.security.jwt.audience=" + TestTokens.AUDIENCE,
		"algotrade.security.public-paths=/api/open/**",
		"algotrade.security.cors.allowed-origins=http://localhost:3000",
		"management.endpoints.web.exposure.include=health,info" })
@AutoConfigureMockMvc
class StarterWebTest {

	static final TestTokens TOKENS = new TestTokens("key-1");

	@Autowired private MockMvc mvc;

	@Test
	void noTokenIs401ProblemWithBearerChallengeAndRequestId() throws Exception {
		mvc.perform(get("/api/me"))
				.andExpect(status().isUnauthorized())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
				.andExpect(header().exists(RequestIdFilter.HEADER))
				.andExpect(jsonPath("$.status").value(401))
				.andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"))
				.andExpect(jsonPath("$.message").value("Authentication required"))
				.andExpect(jsonPath("$.instance").value("/api/me"))
				.andExpect(jsonPath("$.requestId").isNotEmpty());
	}

	@Test
	void invalidTokenIs401InvalidToken() throws Exception {
		String foreign = new TestTokens("key-1").user(7);
		mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + foreign))
				.andExpect(status().isUnauthorized())
				.andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\""))
				.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
	}

	@Test
	void validTokenReachesTheControllerAsTheUser() throws Exception {
		mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(42, "test:read")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.userId").value(42))
				.andExpect(jsonPath("$.fromHelper").value(42))
				.andExpect(jsonPath("$.email").value("owner@example.com"));
	}

	@Test
	void missingScopeIs403Problem() throws Exception {
		mvc.perform(get("/api/scoped").header(HttpHeaders.AUTHORIZATION, bearer(7)))
				.andExpect(status().isForbidden())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"insufficient_scope\""))
				.andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
		mvc.perform(get("/api/scoped").header(HttpHeaders.AUTHORIZATION, bearer(7, "test:read")))
				.andExpect(status().isOk());
	}

	@Test
	void accessDeniedThrownInAControllerIs403Not500() throws Exception {
		mvc.perform(get("/api/denied").header(HttpHeaders.AUTHORIZATION, bearer(7)))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
	}

	@Test
	void healthAndConfiguredPublicPathsNeedNoToken() throws Exception {
		mvc.perform(get("/actuator/health")).andExpect(status().isOk());
		mvc.perform(get("/api/open/ping")).andExpect(status().isOk());
		mvc.perform(get("/actuator/info")).andExpect(status().isUnauthorized());
	}

	@Test
	void mvcErrorsAreProblems() throws Exception {
		mvc.perform(get("/api/nope").header(HttpHeaders.AUTHORIZATION, bearer(7)))
				.andExpect(status().isNotFound())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.code").value("NOT_FOUND"))
				.andExpect(jsonPath("$.requestId").isNotEmpty());

		mvc.perform(post("/api/echo").header(HttpHeaders.AUTHORIZATION, bearer(7))
				.contentType(MediaType.APPLICATION_JSON).content("{bad"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));

		mvc.perform(post("/api/echo").header(HttpHeaders.AUTHORIZATION, bearer(7))
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\":\" \"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
				.andExpect(jsonPath("$.fieldErrors.name").isNotEmpty());

		mvc.perform(get("/api/me").header(HttpHeaders.AUTHORIZATION, bearer(7)).param("x", "1")
				.with(request -> { request.setMethod("DELETE"); return request; }))
				.andExpect(status().isMethodNotAllowed())
				.andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
	}

	@Test
	void unexpectedErrorIs500WithoutInternals() throws Exception {
		mvc.perform(get("/api/boom").header(HttpHeaders.AUTHORIZATION, bearer(7)))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
				.andExpect(content().string(not(containsString("secret-internal-state"))));
	}

	@Test
	void anUnreachableDatabaseIs503ToBeTriedAgainNotAFault() throws Exception {
		mvc.perform(get("/api/outage").header(HttpHeaders.AUTHORIZATION, bearer(7)))
				.andExpect(status().isServiceUnavailable())
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"))
				.andExpect(jsonPath("$.code").value("TEMPORARILY_UNAVAILABLE"))
				.andExpect(content().string(not(containsString("db-host-7"))));
	}

	@Test
	void aConnectionThatBreaksMidCallIsAnOutageButABadCommandIsAFault() throws Exception {
		mvc.perform(get("/api/outage/dropped").header(HttpHeaders.AUTHORIZATION, bearer(7)))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("TEMPORARILY_UNAVAILABLE"));
		mvc.perform(get("/api/outage/bad-command").header(HttpHeaders.AUTHORIZATION, bearer(7)))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
	}

	@Test
	void wellFormedCallerRequestIdIsKeptOthersAreReplaced() throws Exception {
		mvc.perform(get("/api/me").header(RequestIdFilter.HEADER, "frontend-1234abcd"))
				.andExpect(header().string(RequestIdFilter.HEADER, "frontend-1234abcd"))
				.andExpect(jsonPath("$.requestId").value("frontend-1234abcd"));
		mvc.perform(get("/api/me").header(RequestIdFilter.HEADER, "bad id\r\nX-Injected: 1"))
				.andExpect(header().string(RequestIdFilter.HEADER, not(containsString("bad"))));
	}

	@Test
	void corsAllowsOnlyTheConfiguredOrigin() throws Exception {
		mvc.perform(options("/api/me").header(HttpHeaders.ORIGIN, "http://localhost:3000")
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3000"));
		mvc.perform(options("/api/me").header(HttpHeaders.ORIGIN, "https://evil.example")
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
				.andExpect(status().isForbidden());
	}

	private static String bearer(long userId, String... scopes) {
		return "Bearer " + TOKENS.user(userId, scopes);
	}

	@SpringBootApplication
	@Import(TestController.class) // nested classes of a test are not component-scanned
	static class TestApp {

		@Bean
		JwtDecoder jwtDecoder() {
			return AccessTokenDecoders.fromJwkSource(TOKENS.publicKeys(), TestTokens.properties());
		}

		@Bean
		AuthorizationRules testRules() {
			return rules -> rules.requestMatchers(HttpMethod.GET, "/api/scoped").hasAuthority("SCOPE_test:read");
		}
	}

	record EchoRequest(@NotBlank String name) {}

	@RestController
	static class TestController {

		@GetMapping("/api/me")
		Map<String, Object> me(@AuthenticationPrincipal AuthenticatedUser user) {
			return Map.of("userId", user.userId(), "email", user.email(), "fromHelper", CurrentUser.get().userId());
		}

		@GetMapping("/api/scoped")
		String scoped() {
			return "ok";
		}

		@GetMapping("/api/open/ping")
		String ping() {
			return "pong";
		}

		@GetMapping("/api/denied")
		String denied() {
			throw new AccessDeniedException("no");
		}

		@GetMapping("/api/boom")
		String boom() {
			throw new IllegalStateException("secret-internal-state");
		}

		@GetMapping("/api/outage")
		String outage() {
			throw new CannotCreateTransactionException("no connection", new IllegalStateException("db-host-7:5432"));
		}

		@GetMapping("/api/outage/dropped")
		String dropped() {
			throw new UncategorizedDataAccessException("Redis exception", new IOException("aborted")) {};
		}

		@GetMapping("/api/outage/bad-command")
		String badCommand() {
			throw new UncategorizedDataAccessException("Redis exception", new IllegalStateException("WRONGTYPE")) {};
		}

		@PostMapping("/api/echo")
		EchoRequest echo(@Valid @RequestBody EchoRequest request) {
			return request;
		}
	}
}
