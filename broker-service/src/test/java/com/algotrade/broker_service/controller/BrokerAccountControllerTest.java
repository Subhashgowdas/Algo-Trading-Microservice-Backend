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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.broker_service.dto.BrokerAccountView;
import com.algotrade.broker_service.security.config.CorsConfig;
import com.algotrade.broker_service.security.config.SecurityConfig;
import com.algotrade.broker_service.service.BrokerCatalogService;
import com.algotrade.broker_service.service.CredentialService;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;

/** The broker accounts API behind the real security chain, with real signed tokens. */
@WebMvcTest(BrokerAccountController.class)
@Import({ SecurityConfig.class, CorsConfig.class })
class BrokerAccountControllerTest {

	private static final String ISSUER = "algotrade-auth-service";
	private static final KeyPair KEYS = generateKeys();

	@Autowired private MockMvc mockMvc;
	@MockitoBean private CredentialService credentials;
	@MockitoBean private BrokerCatalogService catalog;

	@DynamicPropertySource
	static void jwtProperties(DynamicPropertyRegistry registry) throws Exception {
		Path pem = Files.createTempFile("jwt-public", ".pem");
		pem.toFile().deleteOnExit();
		Files.writeString(pem, "-----BEGIN PUBLIC KEY-----\n"
				+ Base64.getMimeEncoder().encodeToString(KEYS.getPublic().getEncoded())
				+ "\n-----END PUBLIC KEY-----\n", StandardCharsets.US_ASCII);
		registry.add("app.jwt.public-key-path", () -> pem.toUri().toString());
		registry.add("app.jwt.issuer", () -> ISSUER);
	}

	@Test
	void noTokenIs401WithJsonBody() throws Exception {
		mockMvc.perform(get("/api/v1/broker/accounts"))
				.andExpect(status().isUnauthorized())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
	}

	@Test
	void retiredServiceTokenWithoutUserIdIs401() throws Exception {
		String serviceToken = token().subject("broker-service").claim("service", true).compact();

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", "Bearer " + serviceToken))
				.andExpect(status().isUnauthorized());
		verify(credentials, never()).listAccounts(anyLong());
	}

	@Test
	void expiredTokenIs401() throws Exception {
		String expired = token().claim("uid", 7).expiration(new Date(System.currentTimeMillis() - 1000)).compact();

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", "Bearer " + expired))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void tokenFromAnotherIssuerIs401() throws Exception {
		String foreign = token().issuer("someone-else").claim("uid", 7).compact();

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", "Bearer " + foreign))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void accountsAreListedForTheUserInTheToken() throws Exception {
		when(credentials.listAccounts(7)).thenReturn(List.of(new BrokerAccountView("ZERODHA", "Zerodha",
				Map.of("apiKey", "****5678", "apiSecret", "********"), true, Instant.parse("2026-12-07T00:30:00Z"),
				Instant.parse("2026-12-06T04:00:00Z"))));

		mockMvc.perform(get("/api/v1/broker/accounts").header("Authorization", userToken(7)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].brokerCode").value("ZERODHA"))
				.andExpect(jsonPath("$[0].maskedFields.apiSecret").value("********"))
				.andExpect(jsonPath("$[0].connected").value(true));
	}

	@Test
	void savingCredentialsUsesTheTokenUserNeverARequestField() throws Exception {
		when(credentials.saveCredentials(eq(7L), eq("zerodha"), any())).thenReturn(new BrokerAccountView("ZERODHA",
				"Zerodha", Map.of("apiKey", "****5678", "apiSecret", "********"), false, null, null));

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
				.andExpect(status().isBadRequest());
	}

	@Test
	void deleteIs204() throws Exception {
		mockMvc.perform(delete("/api/v1/broker/accounts/zerodha").header("Authorization", userToken(7)))
				.andExpect(status().isNoContent());
		verify(credentials).deleteAccount(7L, "zerodha");
	}

	private static String userToken(long userId) {
		return "Bearer " + token().subject("owner@example.com").claim("uid", userId)
				.claim("roles", List.of("ROLE_USER")).compact();
	}

	private static JwtBuilder token() {
		return Jwts.builder()
				.issuer(ISSUER)
				.issuedAt(new Date())
				.expiration(new Date(System.currentTimeMillis() + 60_000))
				.signWith(KEYS.getPrivate());
	}

	private static KeyPair generateKeys() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(2048);
			return generator.generateKeyPair();
		} catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}
}
