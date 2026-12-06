package com.algotrade.broker_service.security.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;

import com.algotrade.security.AuthorizationRules;
import com.algotrade.security.token.Scopes;

/**
 * broker-service on the shared security starter (token checks, 401/403, errors, CORS). This adds
 * which scope each kind of request needs: reading needs {@code broker:read}; anything that changes
 * state at a broker (credentials, broker login, orders) needs {@code broker:trade}.
 */
@Configuration
public class BrokerSecurityConfig {

	@Bean
	AuthorizationRules brokerScopes() {
		return rules -> rules
				.requestMatchers(HttpMethod.GET, "/api/**").hasAuthority(Scopes.authority(Scopes.BROKER_READ))
				.requestMatchers("/api/**").hasAuthority(Scopes.authority(Scopes.BROKER_TRADE));
	}
}
