package com.algotrade.orderservice.contracts;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.contracts.ContractSpecs.ContractsView;
import com.algotrade.orderservice.contracts.ContractSpecs.FreezeLimitRequest;
import com.algotrade.orderservice.contracts.ContractSpecs.FreezeLimitView;
import com.algotrade.orderservice.contracts.ContractSpecs.MultiplierRequest;
import com.algotrade.orderservice.contracts.ContractSpecs.MultiplierView;
import com.algotrade.security.AuthenticatedUser;

/**
 * Contract multipliers (MCX, CDS, BCD) and freeze limits, kept by the admin: {@code settings:defaults}, reads
 * included. Each change is a new row from its date (now or later, never back-dated).
 */
@RestController
@RequestMapping("/api/admin/contracts")
public class AdminContractsController {

	private final ContractSpecs contracts;

	public AdminContractsController(ContractSpecs contracts) {
		this.contracts = contracts;
	}

	/** Every multiplier and freeze limit of the broker, newest first, {@code inForce} marking those that apply now. */
	@GetMapping
	public ContractsView list(@RequestParam String broker) {
		return contracts.list(broker);
	}

	@PostMapping("/multipliers")
	public MultiplierView addMultiplier(@AuthenticationPrincipal AuthenticatedUser admin,
			@RequestBody MultiplierRequest body) {
		return contracts.addMultiplier(admin.userId(), body);
	}

	@PostMapping("/freeze-limits")
	public FreezeLimitView addFreezeLimit(@AuthenticationPrincipal AuthenticatedUser admin,
			@RequestBody FreezeLimitRequest body) {
		return contracts.addFreezeLimit(admin.userId(), body);
	}
}
