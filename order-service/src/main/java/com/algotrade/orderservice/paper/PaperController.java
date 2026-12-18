package com.algotrade.orderservice.paper;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.trading.TradingDtos.AccountView;
import com.algotrade.orderservice.trading.TradingDtos.PricesBody;
import com.algotrade.orderservice.trading.TradingDtos.ResetBody;
import com.algotrade.orderservice.trading.TradingService;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.Valid;

/**
 * Paper trading controls: the price book (set by hand until market data streams in) and the paper
 * account's starting money.
 */
@RestController
@RequestMapping("/api/paper")
public class PaperController {

	private final TradingService trading;

	public PaperController(TradingService trading) {
		this.trading = trading;
	}

	@GetMapping("/prices")
	public List<Quote> prices() {
		return trading.prices();
	}

	/** Sets prices; waiting paper orders on those instruments fill if the new price reaches them. */
	@PutMapping("/prices")
	public List<Quote> setPrices(@Valid @RequestBody PricesBody body) {
		return trading.updatePrices(body.prices());
	}

	/** Starts the paper account again with this much money (only with no open plans). */
	@PutMapping("/account")
	public AccountView reset(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody ResetBody body) {
		return trading.resetAccount(user.userId(), body.startingCapital());
	}
}
