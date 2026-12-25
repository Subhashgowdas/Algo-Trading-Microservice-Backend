package com.algotrade.authservice.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.security.token.SigningKeys;
import com.algotrade.email.template.store.EmailTemplateAdminController;
import com.algotrade.security.AlgoTradeSecurityProperties;
import com.algotrade.security.AuthorizationRules;
import com.algotrade.security.token.AccessTokenDecoders;
import com.algotrade.security.token.Scopes;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;

/**
 * auth-service on the shared security starter. The starter supplies the filter chain, errors and
 * CORS; this adds what only the token issuer has:
 * <ul>
 *   <li>its own tokens are checked against its own keys in memory, not over HTTP</li>
 *   <li>account endpoints need the {@code profile} scope</li>
 *   <li>email templates ({@code /api/admin/email-templates/**}) need {@code notifications:manage}; the other
 *       admin endpoints (roles) {@code roles:manage}</li>
 * </ul>
 * Public endpoints (login, registration, refresh, logout, password reset, the key set) are
 * listed in {@code algotrade.security.public-paths}.
 */
@Configuration
public class AuthSecurityConfig {

	@Bean
	JwtDecoder jwtDecoder(SigningKeys keys, AlgoTradeSecurityProperties security, JwtProperties jwt) {
		AlgoTradeSecurityProperties.Jwt expected = security.getJwt();
		if (!jwt.getIssuer().equals(expected.getIssuer())) {
			throw new IllegalStateException("app.jwt.issuer and algotrade.security.jwt.issuer differ");
		}
		if (!jwt.getAudiences().contains(expected.getAudience())) {
			throw new IllegalStateException("app.jwt.audiences must include " + expected.getAudience());
		}
		return AccessTokenDecoders.fromJwkSource(new ImmutableJWKSet<>(keys.publicKeys()), expected);
	}

	@Bean
	AuthorizationRules accountRules() {
		return rules -> rules
				.requestMatchers("/api/users/**").hasAuthority(Scopes.authority(Scopes.PROFILE))
				.requestMatchers(EmailTemplateAdminController.PATH + "/**")
						.hasAuthority(Scopes.authority(Scopes.NOTIFICATIONS_MANAGE))
				.requestMatchers("/api/admin/**").hasAuthority(Scopes.authority(Scopes.ROLES_MANAGE));
	}
}
