package com.algotrade.orderservice.paper;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.paper.PaperPriceBook.PaperPrice;
import com.algotrade.orderservice.trading.TradingDtos.AccountView;
import com.algotrade.orderservice.trading.TradingDtos.PricesBody;
import com.algotrade.orderservice.trading.TradingDtos.ResetBody;
import com.algotrade.orderservice.trading.TradingDtos.SlippageBody;
import com.algotrade.orderservice.trading.TradingDtos.SlippageView;
import com.algotrade.orderservice.trading.TradingService;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/**
 * Paper trading controls: the trader's paper prices (live from the broker feed, see
 * {@link PaperPrices}; typed ones only as a fallback) and the paper account's starting money.
 */
@RestController
@RequestMapping("/api/paper")
public class PaperController {

	private final TradingService trading;

	public PaperController(TradingService trading) {
		this.trading = trading;
	}

	/** The trader's own paper prices, each with its source (the feed's broker, or TYPED). */
	@GetMapping("/prices")
	public List<PaperPrice> prices(@AuthenticationPrincipal AuthenticatedUser user) {
		return trading.prices(user.userId());
	}

	/**
	 * Types prices, for when no live price comes; the trader's waiting paper orders on those
	 * instruments fill if the new price reaches them. Refused (409 LIVE_PRICE) while the feed prices it.
	 */
	@PutMapping("/prices")
	public List<PaperPrice> setPrices(@AuthenticationPrincipal AuthenticatedUser user,
			@Valid @RequestBody PricesBody body) {
		return trading.updatePrices(user.userId(), body.prices());
	}

	/** Every run of the paper account (a reset starts the next), newest first, with its results. */
	@GetMapping("/periods")
	public List<PaperPeriods.PeriodView> periods(@AuthenticationPrincipal AuthenticatedUser user) {
		return trading.paperPeriods(user.userId());
	}

	@GetMapping("/slippage")
	public SlippageView slippage(@AuthenticationPrincipal AuthenticatedUser user) {
		return trading.slippage(user.userId());
	}

	/** How much worse than the price paper market and stop orders fill: {@code {"percent":0.05}} (0 to 1; 0: off). */
	@PutMapping("/slippage")
	public SlippageView setSlippage(@AuthenticationPrincipal AuthenticatedUser user,
			@Valid @RequestBody SlippageBody body) {
		return trading.setSlippage(user.userId(), body.percent());
	}

	/** Starts the paper account again with this much money (only with no open plans); the old period is kept. */
	@PutMapping("/account")
	public AccountView reset(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody ResetBody body) {
		return trading.resetAccount(user.userId(), body.startingCapital());
	}
}
