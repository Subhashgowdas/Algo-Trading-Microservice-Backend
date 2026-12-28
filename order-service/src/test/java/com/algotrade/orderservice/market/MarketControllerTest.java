package com.algotrade.orderservice.market;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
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
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

import com.algotrade.orderservice.charges.ChargesEstimateController;
import com.algotrade.orderservice.charges.ChargesEstimator;
import com.algotrade.orderservice.instruments.InstrumentKind;
import com.algotrade.orderservice.market.MarketDtos.MarketQuotes;
import com.algotrade.orderservice.security.OrderSecurityConfig;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.orderservice.trading.TradingExceptionHandler;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.orderservice.watchlist.WatchlistController;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Group;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Item;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Limits;
import com.algotrade.orderservice.watchlist.WatchlistDtos.WatchlistBody;
import com.algotrade.orderservice.watchlist.WatchlistDtos.WatchlistView;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Watchlists;
import com.algotrade.orderservice.watchlist.WatchlistService;
import com.algotrade.orderservice.workspace.WorkspaceController;
import com.algotrade.orderservice.workspace.WorkspaceService;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;
import com.algotrade.security.AlgoTradeSecurityProperties;
import com.algotrade.security.token.AccessTokenDecoders;

/** Prices and watchlists need broker:read, nothing more; behind the real security chain. */
@WebMvcTest(controllers = { MarketController.class, WatchlistController.class, ChargesEstimateController.class,
		WorkspaceController.class }, properties = {
		"algotrade.security.jwt.issuer=" + MarketControllerTest.ISSUER,
		"algotrade.security.jwt.audience=order-service" })
@ImportAutoConfiguration(AlgoTradeSecurityAutoConfiguration.class)
@Import({ OrderSecurityConfig.class, TradingExceptionHandler.class, MarketControllerTest.Keys.class })
class MarketControllerTest {

	static final String ISSUER = "algotrade-auth-service";
	private static final RSAKey KEY = generateKey();

	@Autowired private MockMvc mockMvc;
	@MockitoBean private MarketService market;
	@MockitoBean private WatchlistService watchlists;
	@MockitoBean private WorkspaceService workspace;
	@MockitoBean private BrokerSides trading;
	@MockitoBean private ChargesEstimator estimator;

	@TestConfiguration
	static class Keys {
		@Bean
		JwtDecoder jwtDecoder(AlgoTradeSecurityProperties properties) {
			return AccessTokenDecoders.fromJwkSource(new ImmutableJWKSet<>(new JWKSet(KEY.toPublicJWK())),
					properties.getJwt());
		}
	}

	@Test
	void pricesNeedBrokerReadAndTakeManyInstruments() throws Exception {
		when(trading.brokerFor(any())).thenReturn("PAPER");
		when(market.quotes(anyLong(), any(), any())).thenReturn(new MarketQuotes(List.of(), null, false, "PAPER"));

		mockMvc.perform(get("/api/market/quotes?i=NSE:INFY").header("Authorization", token("profile")))
				.andExpect(status().isForbidden());
		mockMvc.perform(get("/api/market/quotes?i=NSE:INFY&i=NSE:NIFTY 50").header("Authorization", token("broker:read")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.loginNeeded").value(false));
		verify(market).quotes(7L, "PAPER", List.of("NSE:INFY", "NSE:NIFTY 50"));
	}

	@Test
	void theAccountNamedIsCheckedAgainstTheSide() throws Exception {
		when(trading.brokerFor("ZERODHA")).thenThrow(new TradingException(TradingError.MODE_MISMATCH, "Switch to live first."));

		mockMvc.perform(get("/api/market/indices?broker=ZERODHA").header("Authorization", token("broker:read")))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("MODE_MISMATCH"));
		verify(market, org.mockito.Mockito.never()).indices(anyLong(), any());
	}

	@Test
	void watchlistsNeedBrokerReadOnly() throws Exception {
		WatchlistView swing = new WatchlistView(3, "Swing", 0, List.of());
		when(watchlists.all(anyLong())).thenReturn(new Watchlists(List.of(swing), new Limits(20, 250, 20)));
		when(watchlists.create(anyLong(), any())).thenReturn(swing);
		when(watchlists.save(anyLong(), anyLong(), any())).thenReturn(swing);
		String body = "{\"name\":\"Swing\",\"version\":0,\"groups\":[{\"items\":[{\"instrument\":\"NSE:INFY\",\"kind\":\"STOCK\"}]}]}";

		mockMvc.perform(get("/api/watchlists").header("Authorization", token("profile")))
				.andExpect(status().isForbidden());
		mockMvc.perform(get("/api/watchlists").header("Authorization", token("broker:read")))
				.andExpect(status().isOk()).andExpect(jsonPath("$.limits.instruments").value(250))
				.andExpect(jsonPath("$.lists[0].name").value("Swing"));
		mockMvc.perform(send(post("/api/watchlists"), body)).andExpect(status().isCreated());
		mockMvc.perform(send(put("/api/watchlists/3"), body)).andExpect(status().isOk());
		verify(watchlists).save(7L, 3L, new WatchlistBody("Swing", 0L,
				List.of(new Group(null, null, List.of(new Item("NSE:INFY", InstrumentKind.STOCK))))));
		mockMvc.perform(send(put("/api/watchlists/3"), body.replace("NSE:INFY", ""))).andExpect(status().isBadRequest());
		mockMvc.perform(send(put("/api/watchlists/order"), "{\"ids\":[3]}")).andExpect(status().isOk());
		verify(watchlists).reorder(7L, List.of(3L));
		mockMvc.perform(delete("/api/watchlists/3").header("Authorization", token("broker:read")))
				.andExpect(status().isNoContent());
	}

	@Test
	void savedScreensNeedBrokerReadAndTakeAnyJson() throws Exception {
		when(workspace.find(anyLong(), any(), any())).thenReturn(java.util.Optional.empty());

		mockMvc.perform(get("/api/workspace/layouts").header("Authorization", token("profile")))
				.andExpect(status().isForbidden());
		mockMvc.perform(get("/api/workspace/layouts/Morning").header("Authorization", token("broker:read")))
				.andExpect(status().isNoContent());
		mockMvc.perform(send(put("/api/workspace/layouts/Morning"), "{\"dock\":true}")).andExpect(status().isOk());
		verify(workspace).save(org.mockito.ArgumentMatchers.eq(7L), org.mockito.ArgumentMatchers.eq("layouts"),
				org.mockito.ArgumentMatchers.eq("Morning"), any());
	}

	private static MockHttpServletRequestBuilder send(MockHttpServletRequestBuilder request, String body) throws Exception {
		return request.header("Authorization", token("broker:read")).contentType(MediaType.APPLICATION_JSON).content(body);
	}

	@Test
	void chargesEstimateNeedsBrokerReadAndPassesTheQuestionOn() throws Exception {
		when(estimator.estimate(anyLong(), any())).thenThrow(new TradingException(TradingError.NO_CHARGE_RATES, "No rates."));

		mockMvc.perform(get("/api/trading/charges/estimate?broker=ZERODHA&instrument=NSE:INFY&side=BUY&quantity=1&entry=100")
				.header("Authorization", token("profile"))).andExpect(status().isForbidden());
		mockMvc.perform(get("/api/trading/charges/estimate?broker=ZERODHA&instrument=NSE:INFY&side=BUY&quantity=1&entry=100")
				.header("Authorization", token("broker:read")))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_CHARGE_RATES"));
		verify(estimator).estimate(7, new ChargesEstimator.Request("ZERODHA", "NSE:INFY", null,
				com.algotrade.orderservice.trading.OrderSide.BUY, 1, new java.math.BigDecimal("100"), null, false));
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
