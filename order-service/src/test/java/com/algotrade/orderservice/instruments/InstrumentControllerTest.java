package com.algotrade.orderservice.instruments;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;
import com.algotrade.orderservice.security.OrderSecurityConfig;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.orderservice.trading.TradingExceptionHandler;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;
import com.algotrade.security.AlgoTradeSecurityProperties;
import com.algotrade.security.token.AccessTokenDecoders;

/** Who may search and load the instrument list, behind the real security chain with real signed tokens. */
@WebMvcTest(controllers = InstrumentController.class, properties = {
		"algotrade.security.jwt.issuer=" + InstrumentControllerTest.ISSUER,
		"algotrade.security.jwt.audience=order-service" })
@ImportAutoConfiguration(AlgoTradeSecurityAutoConfiguration.class)
@Import({ OrderSecurityConfig.class, TradingExceptionHandler.class, InstrumentControllerTest.Keys.class })
class InstrumentControllerTest {

	static final String ISSUER = "algotrade-auth-service";
	private static final RSAKey KEY = generateKey();

	@Autowired private MockMvc mockMvc;
	@MockitoBean private InstrumentService instruments;
	@MockitoBean private BrokerSides trading;

	@org.junit.jupiter.api.BeforeEach
	void setUp() {
		when(trading.listBroker(any())).thenReturn("ZERODHA");
	}

	@TestConfiguration
	static class Keys {
		@Bean
		JwtDecoder jwtDecoder(AlgoTradeSecurityProperties properties) {
			return AccessTokenDecoders.fromJwkSource(new ImmutableJWKSet<>(new JWKSet(KEY.toPublicJWK())),
					properties.getJwt());
		}
	}

	static final ListStatus STATUS = new ListStatus("ZERODHA", null, 0, false, true, null);

	@Test
	void searchingNeedsBrokerRead() throws Exception {
		when(instruments.search(anyLong(), any(), any(), any(), any(), any(), any())).thenReturn(new SearchResult(List.of(), STATUS));

		mockMvc.perform(get("/api/instruments/search?q=infy").header("Authorization", token("profile")))
				.andExpect(status().isForbidden());
		mockMvc.perform(get("/api/instruments/search?q=infy&exchange=NSE").header("Authorization", token("broker:read")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.list.loading").value(true));
		verify(instruments).search(7L, "ZERODHA", "infy", "NSE", null, null, null);
		mockMvc.perform(get("/api/instruments/search?kind=ETF&kind=STOCK&group=IT&limit=9").header("Authorization", token("broker:read")))
				.andExpect(status().isOk());
		verify(instruments).search(7L, "ZERODHA", null, null, java.util.Set.of(InstrumentKind.ETF, InstrumentKind.STOCK), "IT", 9);
		mockMvc.perform(get("/api/instruments/groups").header("Authorization", token("broker:read"))).andExpect(status().isOk());
		mockMvc.perform(get("/api/instruments/groups").header("Authorization", token("profile"))).andExpect(status().isForbidden());
	}

	@Test
	void theAccountNamedPicksWhoseListIsSearched() throws Exception {
		when(trading.listBroker("PAPER")).thenReturn("ZERODHA"); // paper searches its price feed's list
		when(trading.listBroker("FYERS")).thenThrow(new TradingException(TradingError.MODE_MISMATCH, "Switch to live first."));
		when(instruments.search(anyLong(), any(), any(), any(), any(), any(), any())).thenReturn(new SearchResult(List.of(), STATUS));

		mockMvc.perform(get("/api/instruments/search?q=infy&broker=PAPER").header("Authorization", token("broker:read")))
				.andExpect(status().isOk());
		verify(instruments).search(7L, "ZERODHA", "infy", null, null, null, null);
		mockMvc.perform(get("/api/instruments/status?broker=FYERS").header("Authorization", token("broker:read")))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("MODE_MISMATCH"));
	}

	@Test
	void loadingTheListAgainNeedsBrokerTrade() throws Exception {
		when(instruments.refresh(anyLong(), any())).thenReturn(STATUS);

		mockMvc.perform(post("/api/instruments/refresh").header("Authorization", token("broker:read")))
				.andExpect(status().isForbidden());
		verify(instruments, never()).refresh(anyLong(), any());
		mockMvc.perform(post("/api/instruments/refresh").header("Authorization", token("broker:read broker:trade")))
				.andExpect(status().isOk());
	}

	@Test
	void refusalsCarryTheirCode() throws Exception {
		when(instruments.search(anyLong(), any(), any(), any(), any(), any(), any()))
				.thenThrow(new TradingException(TradingError.INVALID_QUERY, "Type a symbol"));

		mockMvc.perform(get("/api/instruments/search?q=%25").header("Authorization", token("broker:read")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_QUERY"));
	}

	private static String token(String scopes) {
		return token(scopes, "order-service");
	}

	private static String token(String scopes, String audience) {
		Instant now = Instant.now();
		JwtClaimsSet claims = JwtClaimsSet.builder()
				.issuer(ISSUER)
				.audience(List.of(audience))
				.subject("7")
				.issuedAt(now)
				.expiresAt(now.plus(Duration.ofMinutes(5)))
				.claim("email", "owner@example.com")
				.claim("roles", List.of("ROLE_TRADER"))
				.claim("scope", scopes)
				.build();
		JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).type("at+jwt").keyId(KEY.getKeyID()).build();
		return "Bearer " + new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(KEY)))
				.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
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
