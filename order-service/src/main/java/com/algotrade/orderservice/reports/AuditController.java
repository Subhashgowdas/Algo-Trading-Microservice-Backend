package com.algotrade.orderservice.reports;

import java.time.LocalDate;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.security.AuthenticatedUser;

/**
 * The trader's own audit of a day (by default today) or a period, on the side they are working on: what
 * the daily and weekly audit emails say, for any days.
 */
@RestController
@RequestMapping("/api/trading/audit")
public class AuditController {

	private final TradeAudits audits;

	public AuditController(TradeAudits audits) {
		this.audits = audits;
	}

	@GetMapping
	public TradeAudit audit(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
		return audits.of(user.userId(), from, to);
	}
}
