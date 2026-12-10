package com.algotrade.security;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;

/** Signs access tokens the way auth-service does, with a throwaway key. */
public final class TestTokens {

	public static final String ISSUER = "algotrade-auth-service";
	public static final String AUDIENCE = "test-service";

	private final RSAKey key;
	private final NimbusJwtEncoder encoder;

	public TestTokens(String keyId) {
		KeyPair pair = rsa();
		this.key = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey((RSAPrivateKey) pair.getPrivate())
				.keyID(keyId).build();
		this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
	}

	public RSAKey key() {
		return key;
	}

	/** The public half only, as auth-service publishes it. */
	public JWKSource<SecurityContext> publicKeys() {
		return new ImmutableJWKSet<>(new JWKSet(key.toPublicJWK()));
	}

	public static AlgoTradeSecurityProperties.Jwt properties() {
		AlgoTradeSecurityProperties.Jwt properties = new AlgoTradeSecurityProperties().getJwt();
		properties.setIssuer(ISSUER);
		properties.setAudience(AUDIENCE);
		return properties;
	}

	public String user(long userId, String... scopes) {
		return token(claims -> claims.subject(String.valueOf(userId))
				.claim("scope", String.join(" ", scopes)), header -> {});
	}

	/** A valid user token, then changed by the customizers. */
	public String token(Consumer<JwtClaimsSet.Builder> claims, Consumer<JwsHeader.Builder> header) {
		Instant now = Instant.now();
		JwtClaimsSet.Builder claimSet = JwtClaimsSet.builder()
				.issuer(ISSUER)
				.audience(List.of(AUDIENCE, "other-service"))
				.subject("7")
				.issuedAt(now)
				.expiresAt(now.plus(Duration.ofMinutes(5)))
				.id(UUID.randomUUID().toString())
				.claim("email", "owner@example.com")
				.claim("roles", List.of("ROLE_USER"))
				.claim("scope", "test:read");
		claims.accept(claimSet);
		JwsHeader.Builder jws = JwsHeader.with(SignatureAlgorithm.RS256).type("at+jwt").keyId(key.getKeyID());
		header.accept(jws);
		return encoder.encode(JwtEncoderParameters.from(jws.build(), claimSet.build())).getTokenValue();
	}

	private static KeyPair rsa() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(2048);
			return generator.generateKeyPair();
		} catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}
}
