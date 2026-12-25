package com.algotrade.security.internal;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import com.algotrade.security.AuthorizationRules;

/**
 * The internal API between AlgoTrade services ({@value InternalHeaders#PATHS}): the service-key check
 * ({@link InternalApiFilter}), ahead of everything but the request id, and no user token asked for
 * there. Off (404) until {@code app.internal.api-key} is set.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(InternalApiProperties.class)
public class InternalApiAutoConfiguration {

	@Bean
	FilterRegistrationBean<InternalApiFilter> internalApiFilter(InternalApiProperties properties) {
		FilterRegistrationBean<InternalApiFilter> registration = new FilterRegistrationBean<>(new InternalApiFilter(properties));
		registration.addUrlPatterns("/internal/*");
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
		return registration;
	}

	/** Other services send the service key instead of a user token; the filter has checked it. */
	@Bean
	@Order(Ordered.HIGHEST_PRECEDENCE)
	AuthorizationRules internalApiRules() {
		return rules -> rules.requestMatchers(InternalHeaders.PATHS).permitAll();
	}
}
