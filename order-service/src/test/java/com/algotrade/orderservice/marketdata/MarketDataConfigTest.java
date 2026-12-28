package com.algotrade.orderservice.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.instruments.InstrumentCatalog;

/** The instrument catalog never stops the service from starting: without a url or a key it is off and says why. */
class MarketDataConfigTest {

	private static final String KEY = "k".repeat(32);

	private static InstrumentCatalog catalog(String url, String key) {
		return new MarketDataConfig().instrumentCatalog(
				new MarketDataServiceProperties(url == null ? null : URI.create(url), key, Duration.ofSeconds(2)));
	}

	@Test
	void noUrlIsOff() {
		assertThat(catalog(null, KEY).status(1, "ZERODHA").problem()).contains("app.market-data.url is not set");
	}

	@Test
	void noKeyIsOffInsteadOfFailingTheStart() {
		assertThat(catalog("http://localhost:8084", null).status(1, "ZERODHA").problem())
				.contains("INTERNAL_API_KEY is not set");
		assertThat(catalog("http://localhost:8084", "short").status(1, "ZERODHA").problem())
				.contains("INTERNAL_API_KEY is not set");
	}

	@Test
	void urlAndKeyCallMarketData() {
		assertThat(catalog("http://localhost:8084", KEY)).isInstanceOf(MarketDataInstruments.class);
	}
}
