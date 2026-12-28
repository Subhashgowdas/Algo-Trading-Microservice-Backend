package com.algotrade.orderservice.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;

import com.algotrade.security.AuthorizationRules;
import com.algotrade.security.token.Scopes;

/**
 * order-service on the shared security starter. First rule wins:
 * <ul>
 *   <li>{@code /api/admin/**} (platform trading defaults) needs {@code settings:defaults}, reads included</li>
 *   <li>reading one's own settings needs only a valid token: every trader is bound by them</li>
 *   <li>changing one's own settings needs {@code settings:own}</li>
 *   <li>prices ({@code /api/market}), one's own watchlists and price alerts: {@code broker:read}</li>
 *   <li>trading, paper and the instrument list: reading needs {@code broker:read}; placing or changing anything needs {@code broker:trade}</li>
 * </ul>
 */
@Configuration
public class OrderSecurityConfig {

	@Bean
	AuthorizationRules settingsScopes() {
		return rules -> rules
				.requestMatchers("/api/admin/**").hasAuthority(Scopes.authority(Scopes.SETTINGS_DEFAULTS))
				.requestMatchers(HttpMethod.GET, "/api/settings/**").authenticated()
				.requestMatchers("/api/settings/**").hasAuthority(Scopes.authority(Scopes.SETTINGS_OWN))
				// Prices, one's own watchlists, price alerts and saved screens place nothing: reading broker data is enough.
				.requestMatchers("/api/market/**", "/api/watchlists/**", "/api/workspace/**", "/api/trading/alerts/**").hasAuthority(Scopes.authority(Scopes.BROKER_READ))
				.requestMatchers(HttpMethod.GET, "/api/trading/**", "/api/paper/**", "/api/instruments/**")
				.hasAuthority(Scopes.authority(Scopes.BROKER_READ))
				.requestMatchers("/api/trading/**", "/api/paper/**", "/api/instruments/**").hasAuthority(Scopes.authority(Scopes.BROKER_TRADE));
	}
}
