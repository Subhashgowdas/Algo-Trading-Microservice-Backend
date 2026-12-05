package com.algotrade.authservice.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.controller.InternalController;
import com.algotrade.authservice.controller.UserController;
import com.algotrade.authservice.entiry.BrokerCredential;
import com.algotrade.authservice.entiry.EntityStatus;
import com.algotrade.authservice.repository.BrokerCredentialRepository;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.service.jwt.JwtService;

import io.jsonwebtoken.Jwts;

/**
 * Proves the internal API only accepts a valid service token from an allowed service,
 * and that service tokens are never accepted as a user identity (auth review C2, C3, C5).
 */
@WebMvcTest(controllers = {InternalController.class, UserController.class})
@Import({SecurityConfig.class, InternalApiSecurityTest.TestKeys.class})
class InternalApiSecurityTest {

	private static final String CREDENTIALS_URL = "/api/internal/broker-credentials/ZERODHA";
	private static final String USER_EMAIL = "owner@example.com";

	private static final KeyPair SIGNING_KEYS = newRsaKeyPair();
	private static final KeyPair OTHER_KEYS = newRsaKeyPair();

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JwtService jwtService;

	@MockitoBean
	private BrokerCredentialRepository brokerCredentialRepository;

	@MockitoBean
	private UserRepository userRepository;

	@Test
	void internalApiWithoutTokenIsRejected() throws Exception {
		mockMvc.perform(get(CREDENTIALS_URL).header("userEmail", USER_EMAIL))
				.andExpect(status().isUnauthorized())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.message").value("Missing service token"));

		verifyNoInteractions(brokerCredentialRepository);
	}

	@Test
	void internalApiWithUserTokenIsForbidden() throws Exception {
		String userToken = jwtService.generateAccessToken(USER_EMAIL, List.of("ROLE_USER"));

		mockMvc.perform(get(CREDENTIALS_URL).header("userEmail", USER_EMAIL).header(HttpHeaders.AUTHORIZATION, bearer(userToken)))
				.andExpect(status().isForbidden());

		verifyNoInteractions(brokerCredentialRepository);
	}

	@Test
	void internalApiWithTokenSignedByAnotherKeyNeverReachesController() throws Exception {
		String forged = Jwts.builder()
				.issuer(new JwtProperties().getIssuer())
				.subject("broker-service")
				.claim(JwtService.SERVICE_CLAIM, true)
				.expiration(new Date(System.currentTimeMillis() + 60_000))
				.signWith(OTHER_KEYS.getPrivate())
				.compact();

		mockMvc.perform(post(CREDENTIALS_URL).header("userEmail", USER_EMAIL).header(HttpHeaders.AUTHORIZATION, bearer(forged))
						.contentType(MediaType.APPLICATION_JSON).content("{\"apiKey\":\"attacker\"}"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.message").value("Invalid service token"));

		verifyNoInteractions(brokerCredentialRepository, userRepository);
	}

	@Test
	void internalApiWithWrongIssuerIsRejected() throws Exception {
		String wrongIssuer = Jwts.builder()
				.issuer("someone-else")
				.subject("broker-service")
				.claim(JwtService.SERVICE_CLAIM, true)
				.expiration(new Date(System.currentTimeMillis() + 60_000))
				.signWith(SIGNING_KEYS.getPrivate())
				.compact();

		mockMvc.perform(get(CREDENTIALS_URL).header("userEmail", USER_EMAIL).header(HttpHeaders.AUTHORIZATION, bearer(wrongIssuer)))
				.andExpect(status().isUnauthorized());

		verifyNoInteractions(brokerCredentialRepository);
	}

	@Test
	void internalApiWithServiceTokenFromUnknownServiceIsForbidden() throws Exception {
		String otherService = jwtService.generateServiceToken("reporting-service");

		mockMvc.perform(get(CREDENTIALS_URL).header("userEmail", USER_EMAIL).header(HttpHeaders.AUTHORIZATION, bearer(otherService)))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.message").value("Service not allowed"));

		verifyNoInteractions(brokerCredentialRepository);
	}

	@Test
	void internalApiWithValidServiceTokenReturnsCredentials() throws Exception {
		BrokerCredential credential = BrokerCredential.builder()
				.brokerName("ZERODHA")
				.brokerApiConfig(new HashMap<>(Map.of("apiKey", "encrypted-value")))
				.build();
		when(brokerCredentialRepository.findByUserEmailAndBrokerNameAndStatus(USER_EMAIL, "ZERODHA", EntityStatus.ACTV))
				.thenReturn(Optional.of(credential));

		mockMvc.perform(get(CREDENTIALS_URL).header("userEmail", USER_EMAIL).header(HttpHeaders.AUTHORIZATION, bearer(serviceToken())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.ZERODHA.apiKey").value("encrypted-value"));
	}

	@Test
	void internalApiRejectsInvalidBrokerName() throws Exception {
		mockMvc.perform(post("/api/internal/broker-credentials/zerodha;drop").header("userEmail", USER_EMAIL)
						.header(HttpHeaders.AUTHORIZATION, bearer(serviceToken()))
						.contentType(MediaType.APPLICATION_JSON).content("{\"apiKey\":\"x\"}"))
				.andExpect(status().isBadRequest());

		verify(brokerCredentialRepository, never()).save(any());
	}

	@Test
	void internalApiSaveForUnknownUserReturnsNotFound() throws Exception {
		when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());

		mockMvc.perform(post(CREDENTIALS_URL).header("userEmail", "nobody@example.com")
						.header(HttpHeaders.AUTHORIZATION, bearer(serviceToken()))
						.contentType(MediaType.APPLICATION_JSON).content("{\"apiKey\":\"x\"}"))
				.andExpect(status().isNotFound());

		verify(brokerCredentialRepository, never()).save(any());
	}

	@Test
	void internalApiWithoutUserEmailHeaderIsBadRequest() throws Exception {
		mockMvc.perform(get(CREDENTIALS_URL).header(HttpHeaders.AUTHORIZATION, bearer(serviceToken())))
				.andExpect(status().isBadRequest());
	}

	@Test
	void serviceTokenIsNotAcceptedOnUserEndpoints() throws Exception {
		mockMvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, bearer(serviceToken())))
				.andExpect(status().isUnauthorized());

		verifyNoInteractions(userRepository);
	}

	@Test
	void userEndpointWithoutTokenReturnsJson401() throws Exception {
		mockMvc.perform(get("/api/users/me"))
				.andExpect(status().isUnauthorized())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.status").value(401));
	}

	private String serviceToken() {
		return jwtService.generateServiceToken("broker-service");
	}

	private static String bearer(String token) {
		return "Bearer " + token;
	}

	private static KeyPair newRsaKeyPair() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(2048);
			return generator.generateKeyPair();
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/** A JwtService backed by keys generated for this test run, never by files on disk. */
	@TestConfiguration
	static class TestKeys {

		@Bean
		JwtService jwtService() {
			return new JwtService(new JwtProperties(),
					pem("PRIVATE KEY", SIGNING_KEYS.getPrivate().getEncoded()),
					pem("PUBLIC KEY", SIGNING_KEYS.getPublic().getEncoded()));
		}

		private static ByteArrayResource pem(String type, byte[] der) {
			String pem = "-----BEGIN " + type + "-----\n"
					+ Base64.getMimeEncoder().encodeToString(der)
					+ "\n-----END " + type + "-----\n";
			return new ByteArrayResource(pem.getBytes(StandardCharsets.US_ASCII));
		}
	}
}
