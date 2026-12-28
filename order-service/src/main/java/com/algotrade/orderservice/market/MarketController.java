package com.algotrade.orderservice.market;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.market.MarketDtos.Indices;
import com.algotrade.orderservice.market.MarketDtos.MarketQuotes;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.security.AuthenticatedUser;

/**
 * Prices for the trading page: the index strip and the watchlist, for one account. Needs
 * {@code broker:read}. {@code broker} names the account (PAPER, ZERODHA); without it, the side the
 * user's switch is on (PAPER, or the first live broker). A broker of the other side: 409
 * MODE_MISMATCH.
 */
@RestController
@RequestMapping("/api/market")
public class MarketController {

	private final MarketService market;
	private final BrokerSides sides;

	public MarketController(MarketService market, BrokerSides sides) {
		this.market = market;
		this.sides = sides;
	}

	/** E.g. {@code ?i=NSE:INFY&i=NSE:NIFTY 50} (or comma-separated), at most {@code app.market.max-instruments}; in the order asked. */
	@GetMapping("/quotes")
	public MarketQuotes quotes(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(name = "i", required = false) List<String> instruments,
			@RequestParam(required = false) String broker) {
		return market.quotes(user.userId(), sides.brokerFor(broker), instruments);
	}

	/** NIFTY 50, NIFTY BANK and SENSEX. */
	@GetMapping("/indices")
	public Indices indices(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String broker) {
		return market.indices(user.userId(), sides.brokerFor(broker));
	}
}
