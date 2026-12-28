package com.algotrade.orderservice.mode;

import javax.sql.DataSource;

import org.hibernate.cfg.AvailableSettings;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.servlet.HandlerExceptionResolver;

import tools.jackson.databind.json.JsonMapper;

/**
 * Paper and live kept apart: Hibernate opens every session in the bound trading mode's schema (see
 * {@link ModeConnectionProvider}), and each trading request is bound to one mode (see
 * {@link ModeFilter}).
 */
@Configuration(proxyBeanMethods = false)
public class ModeConfig {

	/** After Spring Security's filters (order -100), which say who the user is. */
	static final int FILTER_ORDER = 0;

	@Bean
	ModeConnectionProvider modeConnectionProvider(DataSource dataSource) {
		return new ModeConnectionProvider(dataSource);
	}

	@Bean
	HibernatePropertiesCustomizer modeTenancy(ModeConnectionProvider provider) {
		return properties -> {
			properties.put(AvailableSettings.MULTI_TENANT_CONNECTION_PROVIDER, provider);
			properties.put(AvailableSettings.MULTI_TENANT_IDENTIFIER_RESOLVER, provider);
		};
	}

	/**
	 * @param headerRequired true: a trading request without {@value ModeFilter#HEADER} is refused (once
	 *                       every client sends it); false: the user's switch decides
	 */
	@Bean
	FilterRegistrationBean<ModeFilter> modeFilter(TraderModeService modes, JsonMapper json,
			@Value("${app.trading.mode.header-required:false}") boolean headerRequired,
			@Lazy @Qualifier("handlerExceptionResolver") HandlerExceptionResolver failures) {
		FilterRegistrationBean<ModeFilter> registration = new FilterRegistrationBean<>(
				new ModeFilter(modes, json, headerRequired, failures));
		registration.setOrder(FILTER_ORDER);
		registration.addUrlPatterns("/api/trading/*", "/api/paper/*", "/api/settings/*", "/api/market/*",
				"/api/instruments/*");
		return registration;
	}
}
