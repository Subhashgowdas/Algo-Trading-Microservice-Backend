package com.algotrade.news.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.security.AuthorizationRules;
import com.algotrade.security.token.Scopes;

/** On the shared security starter: whoever may see market data may read the news. */
@Configuration
public class SecurityConfig {

	@Bean
	AuthorizationRules newsScopes() {
		return rules -> rules.requestMatchers("/api/news/**").hasAuthority(Scopes.authority(Scopes.BROKER_READ));
	}
}
