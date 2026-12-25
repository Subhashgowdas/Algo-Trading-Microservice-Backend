package com.algotrade.orderservice.settings;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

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

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

import com.algotrade.orderservice.mode.TraderModeService;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.security.OrderSecurityConfig;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;
import com.algotrade.security.AlgoTradeSecurityProperties;
import com.algotrade.security.token.AccessTokenDecoders;

/** Who may read and change which settings, behind the real security chain with real signed tokens. */
@WebMvcTest(controllers = { SettingsController.class, AdminSettingsController.class }, properties = {
		"algotrade.security.jwt.issuer=" + SettingsControllerTest.ISSUER,
		"algotrade.security.jwt.audience=order-service" })
@ImportAutoConfiguration(AlgoTradeSecurityAutoConfiguration.class)
@Import({ OrderSecurityConfig.class, SettingsExceptionHandler.class, SettingsControllerTest.Keys.class })
class SettingsControllerTest {

	static final String ISSUER = "algotrade-auth-service";
	private static final RSAKey KEY = generateKey();

	@Autowired private MockMvc mockMvc;
	@MockitoBean private SettingsService settings;
	@MockitoBean private TraderModeService modes;

	@org.junit.jupiter.api.BeforeEach
	void onPaper() {
		org.mockito.Mockito.when(modes.current(anyLong())).thenReturn(TradingMode.PAPER);
	}

	@TestConfiguration
	static class Keys {
		@Bean
		JwtDecoder jwtDecoder(AlgoTradeSecurityProperties properties) {
			return AccessTokenDecoders.fromJwkSource(new ImmutableJWKSet<>(new JWKSet(KEY.toPublicJWK())),
					properties.getJwt());
		}
	}

	@Test
	void anyTraderCanReadTheirSettings() throws Exception {
		when(settings.forTrader(eq(7L), any(), any(), any())).thenReturn(List.of());

		mockMvc.perform(get("/api/settings/me?brokers=ZERODHA,FYERS").header("Authorization", token("profile")))
				.andExpect(status().isOk());
		verify(settings).forTrader(7L, Set.of("ROLE_TRADER"), TradingMode.PAPER, List.of("ZERODHA", "FYERS"));
	}

	@Test
	void changingOwnSettingsNeedsSettingsOwn() throws Exception {
		mockMvc.perform(put("/api/settings/me/risk.perTrade.percent").header("Authorization", token("profile"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"1\"}"))
				.andExpect(status().isForbidden());
		verify(settings, never()).setOwn(anyLong(), any(), any(), anyString(), any(), anyString(), any());

		mockMvc.perform(put("/api/settings/me/risk.perTrade.percent").header("Authorization", token("profile settings:own"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"1\",\"userId\":99}"))
				.andExpect(status().isOk());
		verify(settings).setOwn(eq(7L), eq(Set.of("ROLE_TRADER")), eq(TradingMode.PAPER), eq("risk.perTrade.percent"), isNull(), eq("1"),
				isNull());
	}

	@Test
	void roleDefaultsNeedSettingsDefaultsEvenToRead() throws Exception {
		mockMvc.perform(get("/api/admin/settings?role=ROLE_TRADER").header("Authorization", token("profile settings:own")))
				.andExpect(status().isForbidden());
		mockMvc.perform(get("/api/admin/settings?role=ROLE_TRADER").header("Authorization", token("profile settings:defaults")))
				.andExpect(status().isOk());
		verify(settings).forRole("ROLE_TRADER", null);
	}

	@Test
	void refusalsCarryTheirCode() throws Exception {
		when(settings.setForRole(anyLong(), anyString(), anyString(), any(), anyString(), any()))
				.thenThrow(new SettingsException(SettingsError.OUTSIDE_GUARD_RAIL, "too low"));

		mockMvc.perform(put("/api/admin/settings/risk.perTrade.percent?role=ROLE_TRADER")
				.header("Authorization", token("profile settings:defaults"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"0.5\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("OUTSIDE_GUARD_RAIL"));
	}

	@Test
	void aBlankValueIs400() throws Exception {
		mockMvc.perform(put("/api/settings/me/risk.perTrade.percent").header("Authorization", token("settings:own"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"value\":\" \"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	@Test
	void aTokenForAnotherServiceIs401() throws Exception {
		mockMvc.perform(get("/api/settings/me").header("Authorization", token("profile", "broker-service")))
				.andExpect(status().isUnauthorized());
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
