package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.charges.HoldingCost.Kind;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.trading.TradePlan;

/**
 * Records what an MTF position costs while it is held:
 * <ul>
 *   <li>interest for every day from the day after the buy up to the day of the sale, weekends included, on what
 *       the broker funded (the position at its entry less the margin paid). Zerodha's page gives the rate and no
 *       more about the days counted, so the contract note may differ by a day;</li>
 *   <li>the pledge charge when the shares arrive (the day after the buy) and the unpledge charge on the sale.</li>
 * </ul>
 * Shares sold the day they were bought cost none of it. Each cost is recorded once however often this runs, so
 * days missed while the service was down are written when it is back.
 */
@Component
public class HoldingCosts {

	private record Due(Kind kind, LocalDate day) {}

	private final HoldingCostRepository costs;
	private final MtfRates rates;
	private final BrokerRegistry brokers;
	private final ZoneId zone;
	private final Clock clock;

	public HoldingCosts(HoldingCostRepository costs, MtfRates rates, BrokerRegistry brokers, TradingProperties trading,
			Clock clock) {
		this.costs = costs;
		this.rates = rates;
		this.brokers = brokers;
		this.zone = trading.zone();
		this.clock = clock;
	}

	/** What the plan owes by now and is not recorded yet, oldest first. Runs under the trader's lock. */
	List<HoldingCost> recordDue(TradePlan plan) {
		if (plan.getProduct() != Product.MTF || plan.getEntryFilledAt() == null) {
			return List.of();
		}
		Instant now = clock.instant();
		LocalDate arrives = dayOf(plan.getEntryFilledAt()).plusDays(1);
		LocalDate last = dayOf(plan.getClosedAt() == null ? now : plan.getClosedAt());
		if (last.isBefore(arrives)) {
			return List.of();
		}
		Set<Due> recorded = new HashSet<>();
		ofPlan(plan.getId()).forEach(c -> recorded.add(new Due(c.getKind(), c.getDay())));
		String ratesBroker = brokers.marketCode(plan.getBrokerCode(), plan.getUserId());
		String exchange = Segment.exchangeOf(plan.getInstrument());
		BigDecimal borrowed = borrowed(plan);
		List<HoldingCost> made = new ArrayList<>();
		for (LocalDate day = arrives; !day.isAfter(last); day = day.plusDays(1)) {
			Instant start = day.atStartOfDay(zone).toInstant();
			if (day.equals(arrives) && recorded.add(new Due(Kind.PLEDGE, day))) {
				made.add(HoldingCost.of(plan, ratesBroker, Kind.PLEDGE, day, borrowed,
						rates.pledge(ratesBroker, exchange, start).orElse(null), start, now));
			}
			if (borrowed.signum() > 0 && recorded.add(new Due(Kind.INTEREST, day))) {
				made.add(HoldingCost.of(plan, ratesBroker, Kind.INTEREST, day, borrowed,
						rates.interest(ratesBroker, exchange, borrowed, start).orElse(null), start, now));
			}
		}
		if (plan.getClosedAt() != null && recorded.add(new Due(Kind.UNPLEDGE, last))) {
			made.add(HoldingCost.of(plan, ratesBroker, Kind.UNPLEDGE, last, borrowed,
					rates.pledge(ratesBroker, exchange, plan.getClosedAt()).orElse(null), plan.getClosedAt(), now));
		}
		return costs.saveAll(made);
	}

	List<HoldingCost> ofPlan(long planId) {
		return costs.findByPlanIdOrderById(planId);
	}

	/** What the broker funded of the position; nothing when its full value was set aside. */
	private static BigDecimal borrowed(TradePlan plan) {
		return plan.getEntryFillPrice().multiply(BigDecimal.valueOf(plan.getQuantity())).multiply(plan.units())
				.subtract(plan.getBlockedAmount()).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
	}

	private LocalDate dayOf(Instant at) {
		return LocalDate.ofInstant(at, zone);
	}
}
