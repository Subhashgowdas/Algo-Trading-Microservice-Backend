package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.discipline.Quote;

/**
 * Latest prices for paper trading, set by hand (or a test feed) until the market-data service
 * streams real ones. In memory, so one order-service instance and empty after a restart.
 */
@Component
public class PaperPriceBook {

	private final Map<String, Quote> quotes = new ConcurrentHashMap<>();
	private final Clock clock;

	public PaperPriceBook(Clock clock) {
		this.clock = clock;
	}

	public Quote update(String instrument, BigDecimal price) {
		Quote quote = new Quote(instrument, price, clock.instant());
		quotes.put(instrument, quote);
		return quote;
	}

	public Optional<Quote> quote(String instrument) {
		return Optional.ofNullable(quotes.get(instrument));
	}

	public List<Quote> all() {
		return quotes.values().stream().sorted(Comparator.comparing(Quote::instrument)).toList();
	}
}
