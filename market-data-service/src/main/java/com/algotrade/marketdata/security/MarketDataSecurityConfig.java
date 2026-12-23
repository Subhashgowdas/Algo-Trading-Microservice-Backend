package com.algotrade.marketdata.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.security.AuthorizationRules;
import com.algotrade.security.token.Scopes;

/**
 * market-data-service on the shared security starter: all market data needs {@code broker:read}; the
 * internal API takes the service key instead.
 */
@Configuration
public class MarketDataSecurityConfig {

	@Bean
	AuthorizationRules marketDataScopes() {
		return rules -> rules
				// Other services, with the service key instead of a user token (InternalApiFilter checks it).
				.requestMatchers("/internal/**").permitAll()
				.requestMatchers("/api/market-data/**").hasAuthority(Scopes.authority(Scopes.BROKER_READ));
	}
}
