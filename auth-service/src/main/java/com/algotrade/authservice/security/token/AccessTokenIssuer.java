package com.algotrade.authservice.security.token;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.service.access.UserAccess;
import com.algotrade.security.token.AccessTokenClaims;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

/**
 * Issues user access tokens in the platform format ({@link AccessTokenClaims}): {@code sub} is the
 * user id, so an email change never breaks another service's data.
 */
@Component
public class AccessTokenIssuer {

	private final JwtEncoder encoder;
	private final String keyId;
	private final JwtProperties properties;
	private final Clock clock;

	@Autowired
	public AccessTokenIssuer(SigningKeys keys, JwtProperties properties) {
		this(keys, properties, Clock.systemUTC());
	}

	AccessTokenIssuer(SigningKeys keys, JwtProperties properties, Clock clock) {
		this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(keys.signingKey())));
		this.keyId = keys.signingKey().getKeyID();
		this.properties = properties;
		this.clock = clock;
	}

	/** Claim naming the signed-in session (OpenID Connect's {@code sid}), for audit and session checks. */
	public static final String SESSION_ID = "sid";

	public String issue(User user, UserAccess access, UUID sessionId) {
		Instant now = clock.instant();
		JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).type(AccessTokenClaims.TYPE).keyId(keyId).build();
		JwtClaimsSet claims = JwtClaimsSet.builder()
				.issuer(properties.getIssuer())
				.audience(List.copyOf(properties.getAudiences()))
				.subject(String.valueOf(user.getId()))
				.issuedAt(now)
				.expiresAt(now.plus(properties.getAccessTokenTtl()))
				.id(UUID.randomUUID().toString())
				.claim(AccessTokenClaims.EMAIL, user.getEmail())
				.claim(AccessTokenClaims.ROLES, access.roles())
				.claim(AccessTokenClaims.SCOPE, access.scope())
				.claim(SESSION_ID, sessionId.toString())
				.build();
		return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
	}
}
