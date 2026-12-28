package com.algotrade.marketdata;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Market data for one broker account at a time, read with the user's own broker login: live ticks
 * from the Kite ticker, candles (historical from Kite, today's also from live ticks), and the option
 * chain with Greeks. Never another broker's data, never a made-up number.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MarketDataApplication {

	public static void main(String[] args) {
		SpringApplication.run(MarketDataApplication.class, args);
	}
}
