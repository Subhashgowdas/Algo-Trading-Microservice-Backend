package com.algotrade.broker_service.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.broker_service.dto.BrokerAccountView;
import com.algotrade.broker_service.dto.BrokerLoginUrlResponse;
import com.algotrade.broker_service.security.config.BrokerSecurityConfig;
import com.algotrade.broker_service.service.BrokerCatalogService;
import com.algotrade.broker_service.service.BrokerLoginStateService;
import com.algotrade.broker_service.service.BrokerLogoutService;
import com.algotrade.broker_service.service.CredentialService;
import com.algotrade.broker_service.session.SessionState;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;
import com.algotrade.security.AlgoTradeSecurityProperties;
import com.algotrade.security.token.AccessTokenDecoders;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

/** The broker accounts API behind the real security chain (the starter), with real signed tokens. */
@WebMvcTest(controllers = BrokerAccountController.class, properties = {
		"algotrade.security.jwt.issuer=" + BrokerAccountControllerTest.ISSUER,
		"algotrade.security.jwt.audience=broker-service" })
@ImportAutoConfiguration(AlgoTradeSecurityAutoConfiguration.class)
@Import({ BrokerSecurityConfig.class, BrokerAccountControllerTest.Keys.class })
class BrokerAccountControllerTest {

	static final String ISSUER = "algotrade-auth-service";
	private static final RSAKey KEY = generateKey();
	private static final String ALL_SCOPES = "profile broker:read broker:trade";

	@Autowired private MockMvc mockMvc;
	@MockitoBean private CredentialService credentials;
	@MockitoBean private BrokerCatalogService catalog;
	@MockitoBean private BrokerLoginStateService loginStates;
	@MockitoBean private BrokerLogoutService logouts;

	/** auth-service's published key set, as the starter would fetch it. */
	@TestConfiguration
	static class Keys {
		@Bean
		JwtDecoder jwtDecoder(AlgoTradeSecurityProperties properties) {
			return AccessTokenDecoders.fromJwkSource(new ImmutableJWKSet<>(new JWKSet(KEY.toPublicJWK())),
					properties.getJwt());
		}
	}

	@Test
	void loginUrlStartsALoginWithAFreshState() throws Exception {
		when(loginStates.issue(7L, "zerodha")).thenReturn("state-1");
		when(credentials.loginUrl(7L, "zerodha", "state-1")).thenReturn(new BrokerLoginUrlResponse(
				"https://kite.zerodha.com/connect/login?v=3&api_key=k&redirect_params=state%3Dstate-1",
				"http://localhost:3000/ZERODHA/callback"));

		mockMvc.perform(get("/api/v1/broker/accounts/zerodha/login-url").header("Authorization", "Bearer " + token(c -> {})))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.loginUrl", Matchers.containsString("state%3Dstate-1")));
	}

	@Test
	void sessionWithoutStateIsRejectedBeforeTheBrokerIsCalled() throws Exception {
		mockMvc.perform(post("/api/v1/broker/accounts/zerodha/session").header("Authorization", "Bearer " + token(c -> {}))
				.contentType(MediaType.APPLICATION_JSON).content("{\"requestToken\":\"rt\"}"))
				.andExpect(status().isBadRequest());
		verify(credentials, never()).connectSession(anyLong(), anyString(), anyString());
	}

	@Test
	void sessionWithAForeignOrUsedStateIsRejected() throws Exception {
		doThrow(BrokerException.builder(ErrorCode.BROKER_LOGIN_STATE_INVALID, "Start the broker login again.")
				.brokerCode("ZERODHA").build()).when(loginStates).consume(7L, "zerodha", "stolen");

		mockMvc.perform(post("/api/v1/broker/accounts/zerodha/session").header("Authorization", "Bearer " + token(c -> {}))
				.contentType(MediaType.APPLICATION_JSON).content("{\"requestToken\":\"rt\",\"state\":\"stolen\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("BROKER_LOGIN_STATE_INVALID"));
		verify(credentials, never()).connectSession(anyLong(), anyString(), anyString());
	}

	@Test
	void sessionChecksTheStateThenConnects() throws Exception {
		mockMvc.perform(post("/api/v1/broker/accounts/zerodha/session").header("Authorization", "Bearer " + token(c -> {}))
				.contentType(MediaType.APPLICATION_JSON).content("{\"requestToken\":\"rt\",\"state\":\"state-1\"}"))
				.andExpect(status().isOk());
		var order = inOrder(loginStates, credentials);
		order.verify(loginStates).consume(7L, "zerodha", "state-1");
		order.verify(credentials).connectSession(7L, "zerodha", "rt");
	}

	@Test
	void noTokenIs401WithJsonBody() throws Exception {
		mockMvc.perform(get("/api/v1/broker/accounts"))
				.andExpect(status().isUnauthorized())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
	}

	@Test
	void tokenWhoseSubjectIsNotAUserIdIs401() throws Exception {
		String serviceToken = token(c -> c.subject("owner@example.com"));

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", "Bearer " + serviceToken))
				.andExpect(status().isUnauthorized());
		verify(credentials, never()).listAccounts(anyLong());
	}

	@Test
	void expiredTokenIs401() throws Exception {
		Instant past = Instant.now().minus(Duration.ofMinutes(10));
		String expired = token(c -> c.issuedAt(past).expiresAt(past.plusSeconds(60)));

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", "Bearer " + expired))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void tokenForAnotherServiceIs401() throws Exception {
		String other = token(c -> c.audience(List.of("prediction-service")));

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", "Bearer " + other))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
	}

	@Test
	void readOnlyTokenCanListButNotChangeAccounts() throws Exception {
		String readOnly = "Bearer " + token(c -> c.claim("scope", "profile broker:read"));

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", readOnly))
				.andExpect(status().isOk());
		mockMvc.perform(delete("/api/v1/broker/accounts/zerodha").header("Authorization", readOnly))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
		verify(credentials, never()).deleteAccount(anyLong(), anyString());
	}

	@Test
	void brokerAdminApiNeedsTheAdminScopeEvenToRead() throws Exception {
		mockMvc.perform(get("/api/v1/admin/brokers").header("Authorization", userToken(7)))
				.andExpect(status().isForbidden());

		String admin = "Bearer " + token(c -> c.claim("scope", "profile broker:read broker:trade broker:admin"));
		// Passes security; this test slice has no admin controller, so 404 rather than 403.
		mockMvc.perform(get("/api/v1/admin/brokers").header("Authorization", admin))
				.andExpect(status().isNotFound());
	}

	@Test
	void tokenWithoutBrokerScopesCannotReadEither() throws Exception {
		String profileOnly = "Bearer " + token(c -> c.claim("scope", "profile"));

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", profileOnly))
				.andExpect(status().isForbidden());
	}

	@Test
	void tokenFromAnotherIssuerIs401() throws Exception {
		String foreign = token(c -> c.issuer("someone-else"));

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", "Bearer " + foreign))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void accountsAreListedForTheUserInTheToken() throws Exception {
		when(credentials.listAccounts(7)).thenReturn(List.of(new BrokerAccountView("ZERODHA", "Zerodha",
				Map.of("apiKey", "****5678", "apiSecret", "********"), true, SessionState.LIVE,
				Instant.parse("2026-12-07T00:30:00Z"), Instant.parse("2026-12-06T03:55:00Z"),
				Instant.parse("2026-12-06T04:00:00Z"))));

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", userToken(7)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].brokerCode").value("ZERODHA"))
				.andExpect(jsonPath("$[0].maskedFields.apiSecret").value("********"))
				.andExpect(jsonPath("$[0].connected").value(true))
				.andExpect(jsonPath("$[0].sessionState").value("LIVE"));
	}

	@Test
	void savingCredentialsUsesTheTokenUserNeverARequestField() throws Exception {
		when(credentials.saveCredentials(eq(7L), eq("zerodha"), any())).thenReturn(new BrokerAccountView("ZERODHA",
				"Zerodha", Map.of("apiKey", "****5678", "apiSecret", "********"), false, SessionState.NOT_CONNECTED, null, null,
				null));

		mockMvc.perform(put("/api/v1/broker/accounts/zerodha/credentials")
				.header("Authorization", userToken(7))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"userId\":99,\"fields\":{\"apiKey\":\"test-key-abcd5678\",\"apiSecret\":\"s3cr3t\"}}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.maskedFields.apiKey").value("****5678"))
				.andExpect(content().string(Matchers.not(Matchers.containsString("s3cr3t"))));

		verify(credentials).saveCredentials(7L, "zerodha", Map.of("apiKey", "test-key-abcd5678", "apiSecret", "s3cr3t"));
		verify(credentials, never()).saveCredentials(eq(99L), anyString(), any());
	}

	@Test
	void emptyFieldsAre400() throws Exception {
		mockMvc.perform(put("/api/v1/broker/accounts/zerodha/credentials")
				.header("Authorization", userToken(7))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"fields\":{}}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	@Test
	void deleteIs204() throws Exception {
		mockMvc.perform(delete("/api/v1/broker/accounts/zerodha").header("Authorization", userToken(7)))
				.andExpect(status().isNoContent());
		verify(credentials).deleteAccount(7L, "zerodha");
	}

	@Test
	void endingTheSessionLogsOutAtTheBroker() throws Exception {
		mockMvc.perform(delete("/api/v1/broker/accounts/zerodha/session").header("Authorization", userToken(7)))
				.andExpect(status().isNoContent());
		verify(logouts).logout(7L, "zerodha");
		verify(credentials, never()).clearSession(anyLong(), anyString());
	}

	private static String userToken(long userId) {
		return "Bearer " + token(c -> c.subject(String.valueOf(userId)));
	}

	/** A valid user token as auth-service issues it, then changed by {@code customizer}. */
	private static String token(Consumer<JwtClaimsSet.Builder> customizer) {
		Instant now = Instant.now();
		JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
				.issuer(ISSUER)
				.audience(List.of("auth-service", "broker-service"))
				.subject("7")
				.issuedAt(now)
				.expiresAt(now.plus(Duration.ofMinutes(5)))
				.claim("email", "owner@example.com")
				.claim("roles", List.of("ROLE_USER"))
				.claim("scope", ALL_SCOPES);
		customizer.accept(claims);
		JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).type("at+jwt").keyId(KEY.getKeyID()).build();
		return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(KEY)))
				.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
	}

	private static RSAKey generateKey() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(2048);
			KeyPair pair = generator.generateKeyPair();
			return new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey((RSAPrivateKey) pair.getPrivate())
					.keyID("test-key").build();
		} catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}
}
