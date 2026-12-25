package com.algotrade.notification.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.security.AuthorizationRules;
import com.algotrade.security.token.Scopes;

/** On the shared security starter: a user's own choices need {@code profile}, everything of the admins {@code notifications:manage}. */
@Configuration
public class SecurityConfig {

	@Bean
	AuthorizationRules notificationScopes() {
		return rules -> rules
				.requestMatchers("/api/admin/**").hasAuthority(Scopes.authority(Scopes.NOTIFICATIONS_MANAGE))
				.requestMatchers("/api/notifications/**").hasAuthority(Scopes.authority(Scopes.PROFILE));
	}
}
