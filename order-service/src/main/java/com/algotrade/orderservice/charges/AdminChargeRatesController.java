package com.algotrade.orderservice.charges;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.charges.ChargeRatesService.RateRequest;
import com.algotrade.orderservice.charges.ChargeRatesService.RateView;
import com.algotrade.security.AuthenticatedUser;

/**
 * The charge rate table (brokerage, STT, exchange, SEBI, stamp, IPFT, DP, GST per broker and segment),
 * kept by the admin: {@code settings:defaults}, reads included. Brokers publish no rates API, so the
 * admin enters them as exchanges, SEBI and the government change them.
 */
@RestController
@RequestMapping("/api/admin/charge-rates")
public class AdminChargeRatesController {

	private final ChargeRatesService rates;

	public AdminChargeRatesController(ChargeRatesService rates) {
		this.rates = rates;
	}

	/** Every rate of the broker, newest first, with {@code inForce} marking those that apply now. */
	@GetMapping
	public List<RateView> list(@RequestParam String broker) {
		return rates.list(broker);
	}

	/** A new rate from {@code effectiveFrom} (default now; never in the past). The old row stays as it was. */
	@PostMapping
	public RateView add(@AuthenticationPrincipal AuthenticatedUser admin, @RequestBody RateRequest body) {
		return rates.add(admin.userId(), body);
	}
}
