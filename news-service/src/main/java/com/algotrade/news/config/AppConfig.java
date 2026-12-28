package com.algotrade.news.config;

import java.time.Clock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** One clock in the market's zone, so tests can fix the time. */
@Configuration
public class AppConfig {

	@Bean
	Clock clock(NewsProperties properties) {
		return Clock.system(properties.zone());
	}

	/** Sources are read on a schedule; {@code app.scheduling.enabled=false} turns it off (tests). */
	@Configuration
	@EnableScheduling
	@ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)
	static class Scheduling {}
}
