package com.algotrade.security.token;

import java.net.MalformedURLException;
import java.net.URI;
import java.util.Objects;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import com.algotrade.security.AlgoTradeSecurityProperties;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;

/**
 * Access-token decoders with the platform's rules. A token is accepted only if all hold:
 * <ul>
 *   <li>signed RS256 by a key in the key set (no {@code none}, no HMAC, no key from the token itself)</li>
 *   <li>header {@code typ} is {@value AccessTokenClaims#TYPE}</li>
 *   <li>{@code exp} present and not passed, {@code nbf} reached (with the configured clock skew)</li>
 *   <li>{@code iss} equals the configured issuer, {@code aud} contains this service</li>
 *   <li>{@code sub} is a positive user id</li>
 * </ul>
 */
public final class AccessTokenDecoders {

	private static final int JWK_SET_SIZE_LIMIT = 64 * 1024;

	private AccessTokenDecoders() {}

	/** Fetches auth-service's published key set; cached, refreshed when an unknown key id appears. */
	public static JwtDecoder fromJwkSetUri(AlgoTradeSecurityProperties.Jwt properties) {
		URI uri = Objects.requireNonNull(properties.getJwkSetUri(),
				"algotrade.security.jwt.jwk-set-uri must be set (auth-service's /.well-known/jwks.json)");
		DefaultResourceRetriever retriever = new DefaultResourceRetriever(
				(int) properties.getJwkSetConnectTimeout().toMillis(),
				(int) properties.getJwkSetReadTimeout().toMillis(),
				JWK_SET_SIZE_LIMIT);
		try {
			JWKSource<SecurityContext> keys = JWKSourceBuilder.create(uri.toURL(), retriever)
					.retrying(true)
					.build();
			return fromJwkSource(keys, properties);
		} catch (MalformedURLException | IllegalArgumentException ex) {
			throw new IllegalArgumentException("Invalid algotrade.security.jwt.jwk-set-uri: " + uri, ex);
		}
	}

	/** Uses the given keys directly, e.g. auth-service's own key set or a test key. */
	public static JwtDecoder fromJwkSource(JWKSource<SecurityContext> keys, AlgoTradeSecurityProperties.Jwt properties) {
		DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
		processor.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(new JOSEObjectType(AccessTokenClaims.TYPE)));
		processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keys));
		// Claims are checked by Spring's validators below, so failures carry OAuth2 error codes.
		processor.setJWTClaimsSetVerifier((claims, context) -> {});

		NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
		decoder.setJwtValidator(validator(properties));
		return decoder;
	}

	static OAuth2TokenValidator<Jwt> validator(AlgoTradeSecurityProperties.Jwt properties) {
		return new DelegatingOAuth2TokenValidator<>(
				requireClaim(JwtClaimNames.EXP),
				new JwtTimestampValidator(properties.getClockSkew()),
				new JwtIssuerValidator(Objects.requireNonNull(properties.getIssuer(), "issuer")),
				new JwtAudienceValidator(Objects.requireNonNull(properties.getAudience(), "audience")),
				AccessTokenDecoders::validateSubject);
	}

	private static OAuth2TokenValidator<Jwt> requireClaim(String claim) {
		return jwt -> jwt.hasClaim(claim)
				? OAuth2TokenValidatorResult.success()
				: invalid("The " + claim + " claim is required");
	}

	private static OAuth2TokenValidatorResult validateSubject(Jwt jwt) {
		return parseUserId(jwt.getSubject()) > 0
				? OAuth2TokenValidatorResult.success()
				: invalid("The sub claim must be a user id");
	}

	/** @return the user id, or -1 when {@code subject} is not a positive decimal number */
	public static long parseUserId(String subject) {
		if (subject == null || subject.isEmpty() || subject.length() > 18 || subject.charAt(0) == '0'
				|| !subject.chars().allMatch(c -> c >= '0' && c <= '9')) {
			return -1;
		}
		return Long.parseLong(subject);
	}

	private static OAuth2TokenValidatorResult invalid(String description) {
		return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", description, null));
	}
}
