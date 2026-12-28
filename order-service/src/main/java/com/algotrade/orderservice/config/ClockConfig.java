package com.algotrade.orderservice.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** One clock for the service, in the exchange's zone, so tests can fix the time. */
@Configuration
public class ClockConfig {

	@Bean
	Clock clock(TradingProperties trading) {
		return Clock.system(trading.zone());
	}
}
