package com.algotrade.marketdata.api;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.marketdata.feed.BrokerFeeds;
import com.algotrade.marketdata.port.QuoteSnapshot.Use;
import com.algotrade.marketdata.stream.QuoteReader;
import com.algotrade.security.internal.InternalApiFilter;

/**
 * Prices for other AlgoTrade services (order-service), behind the service key ({@link InternalApiFilter}),
 * never from a browser and never in the API docs. The same answer as {@code /api/market-data/quotes}, for
 * the user named: read with that user's own login to {@code broker} (none, or PAPER: see {@link BrokerFeeds}), the stream when live. Asking keeps the
 * instruments streamed for a while, so a service that polls reads the stream, not the broker's quote API;
 * open positions and waiting orders depend on it, so they are streamed before anything else.
 */
@RestController
@RequestMapping("/internal/v1/quotes")
public class InternalQuotesController {

	private final BrokerFeeds feeds;

	InternalQuotesController(BrokerFeeds feeds) {
		this.feeds = feeds;
	}

	@GetMapping
	public QuoteReader.QuoteList quotes(@RequestParam long userId, @RequestParam(name = "i") List<String> instruments,
			@RequestParam(required = false) String mode, @RequestParam(required = false) String broker) {
		return feeds.of(broker, userId).quotes().read(userId, MarketDataController.names(instruments, 500),
				MarketDataController.mode(mode), Use.RELIED_ON);
	}
}
