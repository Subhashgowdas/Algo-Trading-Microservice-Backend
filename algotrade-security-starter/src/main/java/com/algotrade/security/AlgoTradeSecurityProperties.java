package com.algotrade.security;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * {@code algotrade.security.*}: the same few lines in every service.
 *
 * <pre>
 * algotrade:
 *   security:
 *     jwt:
 *       issuer: algotrade-auth-service
 *       audience: broker-service                       # this service's name in the token's aud
 *       jwk-set-uri: http://localhost:8081/.well-known/jwks.json
 *     public-paths: [ /api/public/** ]                 # optional; health checks are always public
 *     cors:
 *       allowed-origins: [ http://localhost:3000 ]
 * </pre>
 */
@Validated
@ConfigurationProperties(prefix = "algotrade.security")
public class AlgoTradeSecurityProperties {

	@Valid
	private final Jwt jwt = new Jwt();

	@Valid
	private final Cors cors = new Cors();

	/** Paths anyone may call without a token (Ant-style patterns). */
	private List<String> publicPaths = new ArrayList<>();

	public Jwt getJwt() {
		return jwt;
	}

	public Cors getCors() {
		return cors;
	}

	public List<String> getPublicPaths() {
		return publicPaths;
	}

	public void setPublicPaths(List<String> publicPaths) {
		this.publicPaths = publicPaths;
	}

	public static class Jwt {

		/** Expected {@code iss} of every access token. */
		@NotBlank
		private String issuer;

		/** This service's name; the token's {@code aud} must contain it. */
		@NotBlank
		private String audience;

		/**
		 * auth-service's public key set. Keys are fetched on first use and cached; an unknown
		 * key id triggers a refresh, so auth-service can rotate keys without redeploying this
		 * service. Not needed when the service defines its own JwtDecoder (auth-service does).
		 */
		private URI jwkSetUri;

		/** Allowed clock difference between auth-service and this service. */
		@NotNull
		private Duration clockSkew = Duration.ofSeconds(30);

		@NotNull
		private Duration jwkSetConnectTimeout = Duration.ofSeconds(2);

		@NotNull
		private Duration jwkSetReadTimeout = Duration.ofSeconds(2);

		public String getIssuer() {
			return issuer;
		}

		public void setIssuer(String issuer) {
			this.issuer = issuer;
		}

		public String getAudience() {
			return audience;
		}

		public void setAudience(String audience) {
			this.audience = audience;
		}

		public URI getJwkSetUri() {
			return jwkSetUri;
		}

		public void setJwkSetUri(URI jwkSetUri) {
			this.jwkSetUri = jwkSetUri;
		}

		public Duration getClockSkew() {
			return clockSkew;
		}

		public void setClockSkew(Duration clockSkew) {
			this.clockSkew = clockSkew;
		}

		public Duration getJwkSetConnectTimeout() {
			return jwkSetConnectTimeout;
		}

		public void setJwkSetConnectTimeout(Duration jwkSetConnectTimeout) {
			this.jwkSetConnectTimeout = jwkSetConnectTimeout;
		}

		public Duration getJwkSetReadTimeout() {
			return jwkSetReadTimeout;
		}

		public void setJwkSetReadTimeout(Duration jwkSetReadTimeout) {
			this.jwkSetReadTimeout = jwkSetReadTimeout;
		}
	}

	public static class Cors {

		/**
		 * An origin is scheme, host and optional port, no path. Rejecting anything else also catches
		 * an unset variable: property binding leaves {@code ${CORS_ALLOWED_ORIGINS}} as literal text,
		 * which would otherwise start a service that silently blocks every browser call.
		 */
		static final String ORIGIN = "https?://(\\[[0-9A-Fa-f:.]+]|[A-Za-z0-9.-]+)(:\\d{1,5})?";

		/** Browser origins allowed to call this service. Empty: no cross-origin calls. */
		private List<@Pattern(regexp = ORIGIN,
				message = "must be an origin such as https://app.example.com (scheme, host, optional port; no path)")
				String> allowedOrigins = new ArrayList<>();

		public List<String> getAllowedOrigins() {
			return allowedOrigins;
		}

		public void setAllowedOrigins(List<String> allowedOrigins) {
			this.allowedOrigins = allowedOrigins;
		}
	}
}
