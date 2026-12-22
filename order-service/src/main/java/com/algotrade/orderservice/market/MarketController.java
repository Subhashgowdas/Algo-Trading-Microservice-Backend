package com.algotrade.orderservice.market;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.market.MarketDtos.Indices;
import com.algotrade.orderservice.market.MarketDtos.MarketQuotes;
import com.algotrade.security.AuthenticatedUser;

/** Prices for the trading page: the index strip and the watchlist. Needs {@code broker:read}. */
@RestController
@RequestMapping("/api/market")
public class MarketController {

	private final MarketService market;

	public MarketController(MarketService market) {
		this.market = market;
	}

	/** E.g. {@code ?i=NSE:INFY&i=NSE:NIFTY 50} (or comma-separated), at most 60; in the order asked. */
	@GetMapping("/quotes")
	public MarketQuotes quotes(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(name = "i", required = false) List<String> instruments) {
		return market.quotes(user.userId(), instruments);
	}

	/** NIFTY 50, NIFTY BANK and SENSEX. */
	@GetMapping("/indices")
	public Indices indices(@AuthenticationPrincipal AuthenticatedUser user) {
		return market.indices(user.userId());
	}
}
