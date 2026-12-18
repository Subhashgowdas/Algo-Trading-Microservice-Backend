package com.algotrade.broker_service.internal;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/** The internal API's key check, ahead of everything but the request id. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InternalApiProperties.class)
public class InternalApiConfig {

	@Bean
	FilterRegistrationBean<InternalApiFilter> internalApiFilter(InternalApiProperties properties) {
		FilterRegistrationBean<InternalApiFilter> registration = new FilterRegistrationBean<>(new InternalApiFilter(properties));
		registration.addUrlPatterns("/internal/*");
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
		return registration;
	}
}
