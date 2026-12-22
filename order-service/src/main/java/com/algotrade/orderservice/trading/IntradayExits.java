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

import com.algotrade.orderservice.broker.Product;
import com.algotrade.orderservice.discipline.Intraday;

/**
 * Closes intraday (MIS) plans before the broker squares them off. The broker's square-off would
 * also cancel the plan's stop and target and charge for it; so at AlgoTrade's exit time an open
 * position is closed at market and a waiting entry is cancelled. Paper does the same, so practice
 * matches the real thing. An exit the broker refuses is tried again a minute later.
 */
@Component
public class IntradayExits {

	private static final Logger log = LoggerFactory.getLogger(IntradayExits.class);
	static final Duration RETRY_AFTER = Duration.ofMinutes(1);

	private final OrderManager manager;
	private final TradePlanRepository plans;
	private final IntradayHours hours;
	private final Clock clock;
	private final Map<Long, Instant> tried = new ConcurrentHashMap<>();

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
		for (TradePlan plan : plans.findByProductAndStatusIn(Product.MIS,
				EnumSet.of(PlanStatus.PENDING_ENTRY, PlanStatus.OPEN))) {
			Instant exitAt = hours.on(plan.getInstrument(), now).map(Intraday::exitAt)
					// No time known for the exchange: such a plan was never allowed, so close it.
					.orElse(now);
			Instant last = tried.get(plan.getId());
			if (now.isBefore(exitAt) || (last != null && now.isBefore(last.plus(RETRY_AFTER)))) {
				continue;
			}
			tried.put(plan.getId(), now);
			try {
				manager.squareOff(plan.getUserId(), plan.getId());
			} catch (RuntimeException e) {
				log.error("Intraday exit of plan {} failed; trying again in {}", plan.getId(), RETRY_AFTER, e);
			}
		}
		tried.keySet().removeIf(id -> tried.get(id).isBefore(now.minus(Duration.ofHours(12))));
	}
}
