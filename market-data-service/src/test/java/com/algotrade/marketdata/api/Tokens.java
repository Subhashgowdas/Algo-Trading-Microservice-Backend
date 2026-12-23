package com.algotrade.marketdata.api;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.algotrade.security.AlgoTradeSecurityProperties;
import com.algotrade.security.token.AccessTokenDecoders;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

/** Real signed access tokens for controller tests, checked by the real security chain. */
public final class Tokens {

	public static final String ISSUER = "algotrade-auth-service";
	public static final String AUDIENCE = "market-data-service";
	private static final RSAKey KEY = generateKey();

	private Tokens() {}

	/** The decoder the starter would build from auth-service's JWKS, on the test key. */
	@TestConfiguration
	public static class Keys {
		@Bean
		JwtDecoder jwtDecoder(AlgoTradeSecurityProperties properties) {
			return AccessTokenDecoders.fromJwkSource(new ImmutableJWKSet<>(new JWKSet(KEY.toPublicJWK())),
					properties.getJwt());
		}
	}

	/** "Bearer ..." for user 7 with these scopes. */
	public static String bearer(String scopes) {
		return bearer(scopes, AUDIENCE);
	}

	public static String bearer(String scopes, String audience) {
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
