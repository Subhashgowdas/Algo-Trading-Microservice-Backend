package com.algotrade.security.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;

import com.algotrade.security.AuthenticatedUser;
import com.algotrade.security.TestTokens;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;

class AccessTokenDecodersTest {

	private final TestTokens tokens = new TestTokens("key-1");
	private final JwtDecoder decoder = AccessTokenDecoders.fromJwkSource(tokens.publicKeys(), TestTokens.properties());

	@Test
	void validTokenBecomesTheUserWithRolesAndScopesAsAuthorities() {
		Jwt jwt = decoder.decode(tokens.user(42, "broker:read", "broker:trade"));

		UserAuthenticationToken authentication = new AccessTokenAuthenticationConverter().convert(jwt);
		AuthenticatedUser user = authentication.getPrincipal();

		assertThat(user.userId()).isEqualTo(42);
		assertThat(user.email()).isEqualTo("owner@example.com");
		assertThat(user.roles()).containsExactly("ROLE_USER");
		assertThat(user.scopes()).containsExactlyInAnyOrder("broker:read", "broker:trade");
		assertThat(authentication.getName()).isEqualTo("42");
		assertThat(authentication.getAuthorities()).extracting(Object::toString)
				.containsExactlyInAnyOrder("ROLE_USER", "SCOPE_broker:read", "SCOPE_broker:trade");
		assertThat(authentication.getCredentials()).isEqualTo("");
	}

	@Test
	void expiredTokenIsRejectedOnceTheClockSkewHasPassed() {
		Instant past = Instant.now().minus(Duration.ofMinutes(10));
		String expired = tokens.token(c -> c.issuedAt(past).expiresAt(past.plusSeconds(60)), h -> {});
		assertInvalid(expired, "expired");

		Instant recent = Instant.now().minusSeconds(10); // within the 30 s skew
		assertThat(decoder.decode(tokens.token(c -> c.expiresAt(recent).issuedAt(recent.minusSeconds(60)), h -> {})))
				.isNotNull();
	}

	@Test
	void tokenNotYetValidIsRejected() {
		assertInvalid(tokens.token(c -> c.notBefore(Instant.now().plus(Duration.ofMinutes(5))), h -> {}), "before");
	}

	@Test
	void tokenWithoutExpiryIsRejected() {
		String forever = tokens.token(c -> c.claims(claims -> claims.remove("exp")), h -> {});
		assertInvalid(forever, "exp");
	}

	@Test
	void otherIssuerIsRejected() {
		assertInvalid(tokens.token(c -> c.issuer("someone-else"), h -> {}), "iss");
	}

	@Test
	void tokenForAnotherServiceIsRejected() {
		assertInvalid(tokens.token(c -> c.audience(List.of("prediction-service")), h -> {}), "aud");
	}

	@Test
	void subjectMustBeAUserId() {
		for (String subject : List.of("owner@example.com", "0", "-7", "007", "12345678901234567890")) {
			assertInvalid(tokens.token(c -> c.subject(subject), h -> {}), "sub");
		}
		assertInvalid(tokens.token(c -> c.claims(claims -> claims.remove("sub")), h -> {}), "sub");
	}

	@Test
	void jwtThatIsNotAnAccessTokenIsRejected() {
		// e.g. an ID token or any other JWT signed with the same key
		assertThatThrownBy(() -> decoder.decode(tokens.token(c -> {}, h -> h.type("JWT"))))
				.isInstanceOf(JwtException.class);
		assertThatThrownBy(() -> decoder.decode(tokens.token(c -> {}, h -> h.headers(m -> m.remove("typ")))))
				.isInstanceOf(JwtException.class);
	}

	@Test
	void tokenSignedWithAnUnpublishedKeyIsRejected() {
		TestTokens attacker = new TestTokens("key-1"); // same kid, different key
		assertThatThrownBy(() -> decoder.decode(attacker.user(7))).isInstanceOf(JwtException.class);
	}

	@Test
	void unsignedAndHmacTokensAreRejected() throws Exception {
		JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(TestTokens.ISSUER).audience(TestTokens.AUDIENCE)
				.subject("7").expirationTime(new java.util.Date(System.currentTimeMillis() + 60_000)).build();

		String unsigned = new PlainJWT(claims).serialize();
		assertThatThrownBy(() -> decoder.decode(unsigned)).isInstanceOf(JwtException.class);

		// alg confusion: HMAC with the public key bytes as the secret
		SignedJWT hmac = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).type(new JOSEObjectType("at+jwt"))
				.keyID("key-1").build(), claims);
		hmac.sign(new MACSigner(tokens.key().toRSAPublicKey().getEncoded()));
		assertThatThrownBy(() -> decoder.decode(hmac.serialize())).isInstanceOf(JwtException.class);
	}

	@Test
	void tamperedPayloadIsRejected() {
		String[] parts = tokens.user(7).split("\\.");
		String payload = new String(Base64.getUrlDecoder().decode(parts[1])).replace("\"sub\":\"7\"", "\"sub\":\"8\"");
		String forged = parts[0] + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes())
				+ "." + parts[2];
		assertThatThrownBy(() -> decoder.decode(forged)).isInstanceOf(JwtException.class);
	}

	@Test
	void duringKeyRotationTokensFromTheOldAndTheNewKeyAreAccepted() {
		TestTokens newKey = new TestTokens("key-2");
		JwtDecoder rotating = AccessTokenDecoders.fromJwkSource(
				new ImmutableJWKSet<>(new JWKSet(List.of(tokens.key().toPublicJWK(), newKey.key().toPublicJWK()))),
				TestTokens.properties());

		assertThat(rotating.decode(tokens.user(7)).getSubject()).isEqualTo("7");
		assertThat(rotating.decode(newKey.user(8)).getSubject()).isEqualTo("8");
	}

	private void assertInvalid(String token, String descriptionFragment) {
		assertThatThrownBy(() -> decoder.decode(token))
				.isInstanceOf(JwtValidationException.class)
				.hasMessageContaining(descriptionFragment);
	}
}
