package com.algotrade.orderservice.charges;

import java.math.BigDecimal;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.security.AuthenticatedUser;

/**
 * The charges of a trade before it is placed, for the order ticket and the option chain:
 * {@code GET /api/trading/charges/estimate?broker=ZERODHA&instrument=NFO:NIFTY26D3124100CE&side=BUY&quantity=75&entry=120.5&exit=135}.
 * Reading, so {@code broker:read}. {@code quantity} is the order's quantity; {@code exit} is optional
 * (without it the answer still gives the breakeven); {@code sameDay} says a CNC or MTF trade is closed
 * the same day; {@code settle} (an NFO or BFO option) holds it to expiry at that underlying settlement price;
 * {@code days} and {@code ownMoney} (MTF) count the interest on what the broker funds.
 */
@RestController
public class ChargesEstimateController {

	private final ChargesEstimator estimator;

	public ChargesEstimateController(ChargesEstimator estimator) {
		this.estimator = estimator;
	}

	@GetMapping("/api/trading/charges/estimate")
	public ChargesEstimator.Estimate estimate(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam String broker, @RequestParam String instrument, @RequestParam OrderSide side,
			@RequestParam int quantity, @RequestParam BigDecimal entry,
			@RequestParam(required = false) BigDecimal exit, @RequestParam(required = false) Product product,
			@RequestParam(defaultValue = "false") boolean sameDay, @RequestParam(required = false) BigDecimal settle,
			@RequestParam(required = false) Integer days, @RequestParam(required = false) BigDecimal ownMoney) {
		return estimator.estimate(user.userId(),
				new ChargesEstimator.Request(broker, instrument, product, side, quantity, entry, exit, sameDay, settle, days,
						ownMoney));
	}
}
