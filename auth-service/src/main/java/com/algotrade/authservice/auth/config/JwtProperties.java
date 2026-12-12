package com.algotrade.authservice.auth.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** {@code app.jwt.*}: how auth-service signs access tokens and how long sessions last. */
@Data
@Validated
@ConfigurationProperties(prefix = "app.jwt")
public class JwtProperties {

	/** RSA private key (PKCS#8 PEM) that signs access tokens. The public key is derived from it. */
	@NotNull
	private Resource privateKeyPath;

	/**
	 * Public keys of retired signing keys, still published at /.well-known/jwks.json so tokens they
	 * signed stay valid until they expire. Remove once the access-token TTL has passed after a rotation.
	 */
	private List<Resource> previousPublicKeyPaths = new ArrayList<>();

	/** {@code iss} of every token; services check it. */
	@NotBlank
	private String issuer = "algotrade-auth-service";

	/** {@code aud}: the services a user token may be sent to. */
	@NotEmpty
	private List<String> audiences = new ArrayList<>(List.of("auth-service", "broker-service"));

	@NotNull
	private Duration accessTokenTtl = Duration.ofMinutes(15);

	@NotNull
	private Duration refreshTokenTtl = Duration.ofDays(7);
}
