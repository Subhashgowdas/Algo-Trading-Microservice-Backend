package com.algotrade.marketdata.api;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.marketdata.options.ExpirySettlements;
import com.algotrade.marketdata.options.ExpirySettlements.Close;
import com.algotrade.security.internal.InternalApiFilter;

/**
 * Verified settlement prices for order-service, behind the service key ({@link InternalApiFilter}): the
 * close of the cash-market instrument a plan saved as its contract's settlement spot, on its expiry day,
 * read with the named user's own Zerodha login.
 */
@RestController
@RequestMapping("/internal/v1/settlement-prices")
public class InternalSettlementsController {

	private final ExpirySettlements settlements;

	public InternalSettlementsController(ExpirySettlements settlements) {
		this.settlements = settlements;
	}

	@GetMapping
	public Close close(@RequestParam long userId, @RequestParam String instrument,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day) {
		return settlements.close(userId, instrument, day);
	}
}
