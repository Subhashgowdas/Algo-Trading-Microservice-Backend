package com.algotrade.brokerservice.internal;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.model.BrokerCredentials;
import com.algotrade.brokerservice.security.config.BrokerSecurityConfig;
import com.algotrade.brokerservice.service.CredentialService;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;
import com.algotrade.security.internal.InternalApiAutoConfiguration;
import com.algotrade.security.internal.InternalHeaders;

/** The internal session API behind the real security chain and the service-key filter. */
class InternalSessionControllerTest {

	static final String KEY = "test-service-key-0123456789abcdefghijklmnop";
	static final String PATH = "/internal/v1/broker-sessions/ZERODHA/users/7";

	@TestConfiguration
	static class NoUserTokens {
		@Bean
		JwtDecoder jwtDecoder() {
			return token -> {
				throw new org.springframework.security.oauth2.jwt.BadJwtException("no user tokens in this test");
			};
		}
	}

	@Nested
	@WebMvcTest(controllers = InternalSessionController.class, properties = {
			"algotrade.security.jwt.issuer=algotrade-auth-service", "algotrade.security.jwt.audience=broker-service",
			"app.internal.api-key=" + KEY })
	@ImportAutoConfiguration({ AlgoTradeSecurityAutoConfiguration.class, InternalApiAutoConfiguration.class })
	@Import({ BrokerSecurityConfig.class, NoUserTokens.class })
	class WithAKey {

		@Autowired MockMvc mockMvc;
		@MockitoBean CredentialService credentials;

		@Test
		void theRightKeyGetsTheLiveSession() throws Exception {
			when(credentials.getActiveCredentials(7L, "ZERODHA")).thenReturn(new BrokerCredentials("ZERODHA", "7",
					"kite_api_key", "secret", null, null, "kite_access_token", 1_797_000_000_000L, Map.of()));

			mockMvc.perform(get(PATH).header(InternalHeaders.INTERNAL_KEY, KEY))
					.andExpect(status().isOk())
					.andExpect(header().string("Cache-Control", "no-store"))
					.andExpect(jsonPath("$.apiKey").value("kite_api_key"))
					.andExpect(jsonPath("$.accessToken").value("kite_access_token"))
					.andExpect(jsonPath("$.expiresAt").exists())
					.andExpect(jsonPath("$.apiSecret").doesNotExist());
		}

		@Test
		void noKeyOrAWrongOneIsRefusedBeforeAnythingIsRead() throws Exception {
			mockMvc.perform(get(PATH))
					.andExpect(status().isUnauthorized())
					.andExpect(jsonPath("$.code").value("INTERNAL_KEY_INVALID"));
			mockMvc.perform(get(PATH).header(InternalHeaders.INTERNAL_KEY, KEY + "x"))
					.andExpect(status().isUnauthorized());
			mockMvc.perform(get(PATH).header("Authorization", "Bearer some.user.token"))
					.andExpect(status().isUnauthorized());
			verify(credentials, never()).getActiveCredentials(anyLong(), anyString());
		}

		@Test
		void noLiveSessionIs404() throws Exception {
			when(credentials.getActiveCredentials(7L, "ZERODHA")).thenThrow(
					BrokerException.builder(ErrorCode.SESSION_EXPIRED, "Log in to the broker again").build());

			mockMvc.perform(get(PATH).header(InternalHeaders.INTERNAL_KEY, KEY))
					.andExpect(status().isNotFound())
					.andExpect(jsonPath("$.code").value("NO_SESSION"));
		}
	}

	@Nested
	@WebMvcTest(controllers = InternalSessionController.class, properties = {
			"algotrade.security.jwt.issuer=algotrade-auth-service", "algotrade.security.jwt.audience=broker-service",
			"app.internal.api-key=too-short" })
	@ImportAutoConfiguration({ AlgoTradeSecurityAutoConfiguration.class, InternalApiAutoConfiguration.class })
	@Import({ BrokerSecurityConfig.class, NoUserTokens.class })
	class WithoutAProperKey {

		@Autowired MockMvc mockMvc;
		@MockitoBean CredentialService credentials;

		@Test
		void theInternalApiIsOff() throws Exception {
			mockMvc.perform(get(PATH).header(InternalHeaders.INTERNAL_KEY, "too-short"))
					.andExpect(status().isNotFound());
			verify(credentials, never()).getActiveCredentials(anyLong(), anyString());
		}
	}
}
