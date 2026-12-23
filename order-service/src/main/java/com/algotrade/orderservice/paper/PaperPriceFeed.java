package com.algotrade.orderservice.paper;

import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.paper.PaperPrices.Read;

/**
 * Fills paper orders on live prices: every {@code app.paper.feed-every} (2 s) it reads, for each
 * trader with open paper orders, the live prices of those instruments with the trader's own login
 * ({@link PaperPrices}), and gives each price the feed answered to {@link PaperExchange#onPrice} for
 * that trader alone. A trader who is not logged in is skipped (their orders wait, or fill on a typed
 * price); one trader's failure never stops the others'.
 */
@Component
public class PaperPriceFeed {

	private static final Logger log = LoggerFactory.getLogger(PaperPriceFeed.class);

	private final PaperExchange exchange;
	private final PaperPrices prices;

	public PaperPriceFeed(PaperExchange exchange, PaperPrices prices) {
		this.exchange = exchange;
		this.prices = prices;
	}

	@Scheduled(fixedDelayString = "${app.paper.feed-every:2000}")
	public void tick() {
		if (!prices.hasFeed()) {
			return;
		}
		Map<Long, List<String>> waiting;
		try {
			waiting = exchange.waiting();
		} catch (RuntimeException e) {
			log.warn("Open paper orders could not be read for the price feed: {}", e.toString());
			return;
		}
		waiting.forEach(this::feed);
	}

	private void feed(long userId, List<String> instruments) {
		try {
			Read read = prices.read(userId, instruments);
			for (String instrument : read.live()) {
				exchange.onPrice(userId, instrument, read.prices().get(instrument).lastPrice());
			}
		} catch (RuntimeException e) {
			log.warn("Paper prices for user {} could not be applied: {}", userId, e.toString());
		}
	}
}
