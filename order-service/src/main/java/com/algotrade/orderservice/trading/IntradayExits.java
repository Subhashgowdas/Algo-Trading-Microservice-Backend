package com.algotrade.orderservice.trading;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.discipline.Intraday;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * Closes intraday (MIS) plans before the broker squares them off. The broker's square-off would
 * also cancel the plan's stop and target and charge for it; so at AlgoTrade's exit time an open
 * position is closed at market and a waiting entry is cancelled. Paper does the same, so practice
 * matches the real thing (each side in its own schema). An exit the broker refuses is tried again a
 * minute later.
 */
@Component
public class IntradayExits {

	private static final Logger log = LoggerFactory.getLogger(IntradayExits.class);
	static final Duration RETRY_AFTER = Duration.ofMinutes(1);

	private final OrderManager manager;
	private final TradePlanRepository plans;
	private final IntradayHours hours;
	private final Clock clock;
	/** Keyed by side and plan id ({@link ModeContext#key}): paper's plan 5 is not live's plan 5. */
	private final Map<String, Instant> tried = new ConcurrentHashMap<>();

	public IntradayExits(OrderManager manager, TradePlanRepository plans, IntradayHours hours, Clock clock) {
		this.manager = manager;
		this.plans = plans;
		this.hours = hours;
		this.clock = clock;
	}

	@Scheduled(fixedDelayString = "${app.trading.intraday.check-every:15000}")
	public void tick() {
		if (!manager.isReady()) {
			return;
		}
		Instant now = clock.instant();
		for (TradingMode mode : TradingMode.values()) {
			try {
				ModeContext.run(mode, () -> tick(mode, now));
			} catch (RuntimeException e) {
				log.error("Intraday exits on {} failed; the next tick tries again", mode, e);
			}
		}
		tried.keySet().removeIf(key -> tried.get(key).isBefore(now.minus(Duration.ofHours(12))));
	}

	private void tick(TradingMode mode, Instant now) {
		for (TradePlan plan : plans.findByProductAndStatusIn(Product.MIS,
				EnumSet.of(PlanStatus.PENDING_ENTRY, PlanStatus.OPEN))) {
			if (TradingMode.of(plan.getBrokerCode()) != mode) {
				continue; // never in a schema of its own side (SQL 15 refuses such a row); checked all the same
			}
			Instant exitAt = hours.on(plan.getBrokerCode(), plan.getInstrument(), now).map(Intraday::exitAt)
					// No time known for the exchange: such a plan was never allowed, so close it.
					.orElse(now);
			String key = ModeContext.key(plan.getId());
			Instant last = tried.get(key);
			if (now.isBefore(exitAt) || (last != null && now.isBefore(last.plus(RETRY_AFTER)))) {
				continue;
			}
			tried.put(key, now);
			try {
				manager.squareOff(plan.getUserId(), plan.getId());
			} catch (RuntimeException e) {
				log.error("Intraday exit of plan {} failed; trying again in {}", key, RETRY_AFTER, e);
			}
		}
	}
}
