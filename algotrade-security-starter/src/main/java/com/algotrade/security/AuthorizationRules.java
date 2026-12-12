package com.algotrade.security;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer;

/**
 * A service's own access rules, e.g. which scope an endpoint needs. Declare one as a bean; rules
 * are applied in bean order, after the public paths and before "everything else needs a token".
 *
 * <pre>
 * &#64;Bean
 * AuthorizationRules brokerRules() {
 *     return rules -> rules.requestMatchers(HttpMethod.GET, "/api/**").hasAuthority("SCOPE_broker:read");
 * }
 * </pre>
 */
@FunctionalInterface
public interface AuthorizationRules {

	void configure(AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry rules);
}
