package com.algotrade.orderservice.trading;

import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * Charges MTF positions for being held (interest a day, and pledging), on paper and live alike: every hour at
 * :02, before the daily snapshots are written, it looks at the positions open now and those closed lately.
 * What was charged already is not charged again, so an hour missed is made up by the next.
 */
@Component
public class HoldingCharges {

	/** A position closed this long ago has been charged everything by now. */
	static final Duration CLOSED_LATELY = Duration.ofDays(8);
	private static final Logger log = LoggerFactory.getLogger(HoldingCharges.class);

	private final OrderManager manager;
	private final TradePlanRepository plans;
	private final Clock clock;

	HoldingCharges(OrderManager manager, TradePlanRepository plans, Clock clock) {
		this.manager = manager;
		this.plans = plans;
		this.clock = clock;
	}

	@Scheduled(cron = "${app.reports.holding-costs-cron:0 2 * * * *}", zone = "${app.trading.zone:Asia/Kolkata}")
	public void tick() {
		for (TradingMode mode : TradingMode.values()) {
			ModeContext.run(mode, () -> {
				for (Long id : plans.held(Product.MTF, clock.instant().minus(CLOSED_LATELY))) {
					try {
						manager.chargeHolding(id);
					} catch (RuntimeException e) {
						log.error("The cost of holding plan {} ({}) could not be charged; the next hour tries again", id, mode, e);
					}
				}
			});
		}
	}
}
