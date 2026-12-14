package com.algotrade.authservice.security.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.core.io.FileSystemResource;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.controller.JwksController;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.service.access.UserAccess;
import com.algotrade.security.AlgoTradeSecurityProperties;
import com.algotrade.security.token.AccessTokenDecoders;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

/**
 * auth-service as the token issuer, checked the way another service checks it: through the JSON
 * published at /.well-known/jwks.json and the starter's decoder.
 */
class AccessTokenIssuerTest {

	private static final java.util.UUID SESSION = java.util.UUID.fromString("3f2504e0-4f89-41d3-9a0c-0305e82c3301");

	private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");

	private static final UserAccess USER =
			new UserAccess(List.of("ROLE_USER"), List.of("profile", "broker:read", "broker:trade"));

	private static final UserAccess ADMIN = new UserAccess(List.of("ROLE_ADMIN", "ROLE_USER"),
			List.of("profile", "broker:admin", "broker:read", "broker:trade", "roles:manage"));

	@TempDir Path dir;

	@Test
	void tokenCarriesTheUserIdAsSubjectAndThePlatformClaims() throws Exception {
		SigningKeys keys = new SigningKeys(properties(writePrivateKey("a", 2048)));
		String token = issuer(keys).issue(user(42), USER, SESSION);

		Jwt jwt = decoderFor("broker-service", publishedKeys(keys)).decode(token);

		assertThat(jwt.getHeaders()).containsEntry("alg", "RS256").containsEntry("typ", "at+jwt")
				.containsEntry("kid", keys.signingKey().getKeyID());
		assertThat(jwt.getSubject()).isEqualTo("42");
		assertThat(jwt.getClaimAsString("iss")).isEqualTo("algotrade-auth-service");
		assertThat(jwt.getAudience()).containsExactly("auth-service", "broker-service");
		assertThat(jwt.getClaimAsString("email")).isEqualTo("owner@example.com");
		assertThat(jwt.getClaimAsStringList("roles")).containsExactly("ROLE_USER");
		assertThat(jwt.getClaimAsString("scope")).isEqualTo("profile broker:read broker:trade");
		assertThat(jwt.getId()).isNotBlank();
		assertThat(jwt.getClaimAsString("sid")).isEqualTo(SESSION.toString());
		assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));
		assertThat(jwt.hasClaim("uid")).isFalse();
	}

	@Test
	void publishedKeySetHoldsNoPrivateKeyMaterial() throws Exception {
		SigningKeys keys = new SigningKeys(properties(writePrivateKey("a", 2048)));

		Map<String, Object> published = new JwksController(keys).jwks().getBody();

		@SuppressWarnings("unchecked")
		List<Map<String, Object>> list = (List<Map<String, Object>>) published.get("keys");
		assertThat(list).singleElement().satisfies(key -> {
			assertThat(key).containsEntry("kty", "RSA").containsEntry("use", "sig").containsEntry("alg", "RS256")
					.containsEntry("kid", keys.signingKey().getKeyID()).containsKeys("n", "e");
			assertThat(key).doesNotContainKeys("d", "p", "q", "dp", "dq", "qi");
		});
	}

	@Test
	void serviceNotInTheAudienceRejectsTheToken() throws Exception {
		SigningKeys keys = new SigningKeys(properties(writePrivateKey("a", 2048)));
		String token = issuer(keys).issue(user(42), USER, SESSION);

		assertThatThrownBy(() -> decoderFor("prediction-service", publishedKeys(keys)).decode(token))
				.isInstanceOf(JwtException.class).hasMessageContaining("aud");
	}

	@Test
	void userWithoutRolesGetsOnlyTheProfileScope() throws Exception {
		SigningKeys keys = new SigningKeys(properties(writePrivateKey("a", 2048)));
		String token = issuer(keys).issue(user(42), new UserAccess(List.of(), List.of("profile")), SESSION);

		assertThat(decoderFor("auth-service", publishedKeys(keys)).decode(token).getClaimAsString("scope"))
				.isEqualTo("profile");
	}

	@Test
	void tokenCarriesEveryRoleAndTheirPermissions() throws Exception {
		SigningKeys keys = new SigningKeys(properties(writePrivateKey("a", 2048)));
		String token = issuer(keys).issue(user(42), ADMIN, SESSION);

		Jwt jwt = decoderFor("auth-service", publishedKeys(keys)).decode(token);
		assertThat(jwt.getClaimAsStringList("roles")).containsExactly("ROLE_ADMIN", "ROLE_USER");
		assertThat(jwt.getClaimAsString("scope")).isEqualTo("profile broker:admin broker:read broker:trade roles:manage");
	}

	@Test
	void keyRotationKeepsIssuedTokensValidUntilTheOldKeyIsRemoved() throws Exception {
		Path keyA = writePrivateKey("a", 2048);
		SigningKeys before = new SigningKeys(properties(keyA));
		String oldToken = issuer(before).issue(user(7), USER, SESSION);

		// Rotate: new private key B; A's public key stays published.
		JwtProperties rotated = properties(writePrivateKey("b", 2048));
		rotated.setPreviousPublicKeyPaths(List.of(new FileSystemResource(writePublicKey(keyA))));
		SigningKeys during = new SigningKeys(rotated);
		String newToken = issuer(during).issue(user(7), USER, SESSION);

		JWKSet published = publishedKeys(during);
		assertThat(published.getKeys()).hasSize(2);
		assertThat(decoderFor("broker-service", published).decode(oldToken).getSubject()).isEqualTo("7");
		assertThat(decoderFor("broker-service", published).decode(newToken).getSubject()).isEqualTo("7");
		assertThat(newToken).isNotEqualTo(oldToken);

		// Later: A removed; its tokens (expired by now in reality) no longer verify.
		SigningKeys after = new SigningKeys(properties(rotated.getPrivateKeyPath().getFile().toPath()));
		assertThatThrownBy(() -> decoderFor("broker-service", publishedKeys(after)).decode(oldToken))
				.isInstanceOf(JwtException.class);
	}

	@Test
	void weakOrMalformedKeysStopTheServiceAtStartup() throws Exception {
		assertThatThrownBy(() -> new SigningKeys(properties(writePrivateKey("weak", 1024))))
				.isInstanceOf(BeanInitializationException.class).hasMessageContaining("2048");

		Path notPem = Files.writeString(dir.resolve("broken.pem"), "not a key");
		assertThatThrownBy(() -> new SigningKeys(properties(notPem))).isInstanceOf(BeanInitializationException.class);

		assertThatThrownBy(() -> new SigningKeys(properties(dir.resolve("missing.pem"))))
				.isInstanceOf(BeanInitializationException.class);
	}

	// ---------------------------------------------------------------- helpers

	private AccessTokenIssuer issuer(SigningKeys keys) {
		// a fixed clock far from now would produce expired tokens; use the real time
		return new AccessTokenIssuer(keys, properties(null), Clock.fixed(Instant.now(), ZoneOffset.UTC));
	}

	/** What a service sees: the JSON from the endpoint, parsed back into keys. */
	private static JWKSet publishedKeys(SigningKeys keys) throws Exception {
		return JWKSet.parse(new JwksController(keys).jwks().getBody());
	}

	private static JwtDecoder decoderFor(String audience, JWKSet published) {
		AlgoTradeSecurityProperties.Jwt expected = new AlgoTradeSecurityProperties().getJwt();
		expected.setIssuer("algotrade-auth-service");
		expected.setAudience(audience);
		return AccessTokenDecoders.fromJwkSource(new ImmutableJWKSet<>(published), expected);
	}

	private static JwtProperties properties(Path privateKey) {
		JwtProperties properties = new JwtProperties();
		if (privateKey != null) {
			properties.setPrivateKeyPath(new FileSystemResource(privateKey));
		}
		return properties;
	}

	private static User user(long id) {
		User user = User.builder().email("owner@example.com").password("hash").build();
		user.setId(id);
		user.setCreatedAt(NOW);
		return user;
	}

	private Path writePrivateKey(String name, int bits) throws Exception {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
		generator.initialize(bits);
		KeyPair pair = generator.generateKeyPair();
		Path file = dir.resolve(name + ".pem");
		Files.writeString(file, pem("PRIVATE KEY", pair.getPrivate().getEncoded()), StandardCharsets.US_ASCII);
		Files.writeString(dir.resolve(name + ".pub.pem"), pem("PUBLIC KEY", pair.getPublic().getEncoded()),
				StandardCharsets.US_ASCII);
		return file;
	}

	private Path writePublicKey(Path privateKey) {
		return privateKey.resolveSibling(privateKey.getFileName().toString().replace(".pem", ".pub.pem"));
	}

	private static String pem(String type, byte[] der) {
		return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder().encodeToString(der) + "\n-----END " + type
				+ "-----\n";
	}
}
