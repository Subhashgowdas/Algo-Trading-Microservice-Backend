package com.algotrade.marketdata.config;

import java.time.Clock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** One clock in the exchange's zone, so tests can fix the time. */
@Configuration
public class AppConfig {

	@Bean
	Clock clock(MarketDataProperties properties) {
		return Clock.system(properties.zone());
	}

	/** The ticker and the streams run on schedules; {@code app.scheduling.enabled=false} turns them off (tests). */
	@Configuration
	@EnableScheduling
	@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
	static class Scheduling {}
}
