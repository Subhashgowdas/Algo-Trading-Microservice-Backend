package com.algotrade.marketdata.api;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.marketdata.internal.InternalApiFilter;

/**
 * Prices for other AlgoTrade services (order-service), behind the service key ({@link InternalApiFilter}),
 * never from a browser and never in the API docs. The same answer as {@code /api/market-data/quotes}, for
 * the user named: read with that user's own Zerodha login, the stream when live. Asking keeps the
 * instruments streamed for a while, so a service that polls reads the ticker, not Kite's quote API.
 */
@RestController
@RequestMapping("/internal/v1/quotes")
public class InternalQuotesController {

	private final QuoteReader reader;

	public InternalQuotesController(QuoteReader reader) {
		this.reader = reader;
	}

	@GetMapping
	public QuoteReader.QuoteList quotes(@RequestParam long userId, @RequestParam(name = "i") List<String> instruments,
			@RequestParam(required = false) String mode) {
		return reader.read(userId, MarketDataController.names(instruments, 500), MarketDataController.mode(mode));
	}
}
