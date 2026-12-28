package com.algotrade.orderservice.reports;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.charges.ChargeAdjustmentRepository;
import com.algotrade.orderservice.charges.Charged;
import com.algotrade.orderservice.charges.ExpirySettlementRepository;
import com.algotrade.orderservice.charges.FillChargeRepository;
import com.algotrade.orderservice.charges.HoldingCostRepository;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradePlanRepository;

/**
 * What happened on the bound side (paper or live) between two days, both included: the positions closed,
 * and everything charged. The daily snapshots and the trade audit are both made from this, so they
 * cannot disagree on what counts. Reads run in the caller's transaction.
 */
@Component
class TradeResults {

	/** @param charged fills, the corrections made, the contracts settled at expiry and the MTF costs of those days */
	record Results(List<TradePlan> closed, List<Charged> charged) {

		/** The same, parted by user, account or instrument. */
		<K> Map<K, Results> by(Function<TradePlan, K> ofPlan, Function<Charged, K> ofCharge) {
			Map<K, Results> parts = new LinkedHashMap<>();
			Function<K, Results> part = key -> parts.computeIfAbsent(key,
					k -> new Results(new ArrayList<>(), new ArrayList<>()));
			closed.forEach(p -> part.apply(ofPlan.apply(p)).closed().add(p));
			charged.forEach(c -> part.apply(ofCharge.apply(c)).charged().add(c));
			return parts;
		}

		Totals totals() {
			return Totals.of(closed, charged);
		}
	}

	private final TradePlanRepository plans;
	private final FillChargeRepository fills;
	private final ChargeAdjustmentRepository adjustments;
	private final ExpirySettlementRepository settlements;
	private final HoldingCostRepository holding;
	private final ZoneId zone;

	TradeResults(TradePlanRepository plans, FillChargeRepository fills, ChargeAdjustmentRepository adjustments,
			ExpirySettlementRepository settlements, HoldingCostRepository holding, TradingProperties trading) {
		this.plans = plans;
		this.fills = fills;
		this.adjustments = adjustments;
		this.settlements = settlements;
		this.holding = holding;
		this.zone = trading.zone();
	}

	/** Everyone's results of these days. */
	Results read(LocalDate fromDay, LocalDate toDay) {
		Instant from = startOf(fromDay);
		Instant to = startOf(toDay.plusDays(1));
		List<Charged> charged = new ArrayList<>();
		charged.addAll(fills.findByFilledAtGreaterThanEqualAndFilledAtLessThanOrderById(from, to));
		charged.addAll(adjustments.findByAtGreaterThanEqualAndAtLessThanOrderById(from, to));
		charged.addAll(settlements.findBySettledAtGreaterThanEqualAndSettledAtLessThanOrderById(from, to));
		charged.addAll(holding.findByAtGreaterThanEqualAndAtLessThanOrderById(from, to));
		return new Results(plans.findByStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(PlanStatus.CLOSED,
				from, to), charged);
	}

	Instant startOf(LocalDate day) {
		return day.atStartOfDay(zone).toInstant();
	}

	LocalDate dayOf(Instant at) {
		return LocalDate.ofInstant(at, zone);
	}
}
