package com.algotrade.security.internal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.security.TestTokens;
import com.algotrade.security.token.AccessTokenDecoders;

/** The internal API in a real app: the service key instead of a user token, and off without a key. */
class InternalApiTest {

	static final String KEY = "internal-key-for-tests-0123456789abcdef";
	static final TestTokens TOKENS = new TestTokens("key-1");

	@Nested
	@SpringBootTest(classes = TestApp.class, properties = { "algotrade.security.jwt.issuer=" + TestTokens.ISSUER,
			"algotrade.security.jwt.audience=" + TestTokens.AUDIENCE, "app.internal.api-key=" + KEY })
	@AutoConfigureMockMvc
	class WithAKey {

		@Autowired MockMvc mvc;

		@Test
		void theServiceKeyIsEnoughNoUserToken() throws Exception {
			mvc.perform(get("/internal/v1/ping").header(InternalHeaders.INTERNAL_KEY, KEY))
					.andExpect(status().isOk())
					.andExpect(content().string("pong"))
					.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
		}

		@Test
		void noKeyOrAWrongOneIs401() throws Exception {
			mvc.perform(get("/internal/v1/ping"))
					.andExpect(status().isUnauthorized())
					.andExpect(jsonPath("$.code").value("INTERNAL_KEY_INVALID"));
			mvc.perform(get("/internal/v1/ping").header(InternalHeaders.INTERNAL_KEY, KEY + "x"))
					.andExpect(status().isUnauthorized());
		}

		@Test
		void theKeyOpensNothingOutsideTheInternalApi() throws Exception {
			mvc.perform(get("/api/ping").header(InternalHeaders.INTERNAL_KEY, KEY))
					.andExpect(status().isUnauthorized())
					.andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
		}
	}

	@Nested
	@SpringBootTest(classes = TestApp.class, properties = { "algotrade.security.jwt.issuer=" + TestTokens.ISSUER,
			"algotrade.security.jwt.audience=" + TestTokens.AUDIENCE, "app.internal.api-key=too-short" })
	@AutoConfigureMockMvc
	class WithoutAKey {

		@Autowired MockMvc mvc;

		@Test
		void theInternalApiIsOff() throws Exception {
			mvc.perform(get("/internal/v1/ping").header(InternalHeaders.INTERNAL_KEY, "too-short"))
					.andExpect(status().isNotFound())
					.andExpect(jsonPath("$.code").value("NOT_FOUND"));
		}
	}

	@SpringBootApplication
	@Import(TestController.class)
	static class TestApp {

		@Bean
		JwtDecoder jwtDecoder() {
			return AccessTokenDecoders.fromJwkSource(TOKENS.publicKeys(), TestTokens.properties());
		}
	}

	@RestController
	static class TestController {

		@GetMapping("/internal/v1/ping")
		String internal() {
			return "pong";
		}

		@GetMapping("/api/ping")
		String api() {
			return "pong";
		}
	}
}
