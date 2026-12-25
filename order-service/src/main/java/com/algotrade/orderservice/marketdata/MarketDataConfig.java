package com.algotrade.orderservice.marketdata;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.orderservice.instruments.InstrumentCatalog;
import com.algotrade.security.internal.InternalClients;

/** market-data-service, the one owner of instrument lists and live prices ({@code app.market-data.*}). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MarketDataServiceProperties.class)
public class MarketDataConfig {

	@Bean
	InstrumentCatalog instrumentCatalog(MarketDataServiceProperties properties) {
		if (!properties.enabled()) {
			return InstrumentCatalog.off("Instrument lists come from market-data-service, and app.market-data.url is not set.");
		}
		if (!InternalClients.usableKey(properties.internalApiKey())) {
			return InstrumentCatalog.off("Instrument lists come from market-data-service, and INTERNAL_API_KEY is not set"
					+ " (at least 32 characters, the same value there).");
		}
		return new MarketDataInstruments(properties);
	}
}
