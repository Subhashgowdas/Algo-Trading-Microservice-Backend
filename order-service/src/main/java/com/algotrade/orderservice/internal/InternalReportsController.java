package com.algotrade.orderservice.internal;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.orderservice.alerts.PriceAlertDtos.ToldPage;
import com.algotrade.orderservice.alerts.PriceAlertService;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.reports.TradeAudit;
import com.algotrade.orderservice.reports.TradeAudits;
import com.algotrade.orderservice.trading.JournalEvent;
import com.algotrade.orderservice.trading.JournalFeed;
import com.algotrade.security.internal.InternalApiFilter;

import io.swagger.v3.oas.annotations.Hidden;

/**
 * What notification-service writes to traders about, behind the service key ({@link InternalApiFilter}),
 * never from a browser. The side (paper or live) is named in every request; an answer never mixes them.
 */
@Hidden
@RestController
@RequestMapping("/internal/v1")
public class InternalReportsController {

	private final TradeAudits audits;
	private final JournalFeed journal;
	private final PriceAlertService priceAlerts;

	public InternalReportsController(TradeAudits audits, JournalFeed journal, PriceAlertService priceAlerts) {
		this.audits = audits;
		this.journal = journal;
		this.priceAlerts = priceAlerts;
	}

	/** The audit of everyone who traded in these days. */
	@GetMapping("/audits")
	public List<TradeAudit> audits(@RequestParam TradingMode mode, @RequestParam LocalDate from, @RequestParam LocalDate to) {
		return ModeContext.call(mode, () -> audits.all(from, to));
	}

	/** Journal lines of these types after {@code after}; without it, only where the journal ends now. */
	@GetMapping("/journal")
	public JournalFeed.Page journal(@RequestParam TradingMode mode, @RequestParam Set<JournalEvent> type,
			@RequestParam(required = false) Long after) {
		return ModeContext.call(mode, () -> journal.after(after, type));
	}

	/** Price alerts crossed after {@code after}; without it, only where they end now. */
	@GetMapping("/price-alerts")
	public ToldPage priceAlerts(@RequestParam TradingMode mode, @RequestParam(required = false) Long after) {
		return ModeContext.call(mode, () -> priceAlerts.toldAfter(after));
	}
}
