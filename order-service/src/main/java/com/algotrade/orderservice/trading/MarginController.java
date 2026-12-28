package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.util.Locale;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.discipline.Side;
import com.algotrade.security.AuthenticatedUser;

import jakarta.validation.constraints.Size;

/**
 * The margin calculator ({@link MarginCalculator}):
 * {@code GET /api/trading/margins?instrument=NSE:INFY&side=LONG&quantity=10}. Without a quantity, one lot; without
 * a price, the last one.
 */
@RestController
public class MarginController {

	private final MarginCalculator calculator;

	public MarginController(MarginCalculator calculator) {
		this.calculator = calculator;
	}

	@GetMapping("/api/trading/margins")
	public MarginTable margins(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) @Size(max = 20) String broker, @RequestParam @Size(max = 50) String instrument,
			@RequestParam(defaultValue = "LONG") Side side, @RequestParam(required = false) Integer quantity,
			@RequestParam(required = false) BigDecimal price) {
		return calculator.table(user.userId(), user.roles(), broker, instrument.trim().toUpperCase(Locale.ROOT), side, quantity,
				price);
	}
}
