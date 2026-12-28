package com.algotrade.orderservice.trading;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.discipline.Intraday;

/**
 * Whether an open position's product can be converted now, and to what: intraday (MIS) to the
 * product it would be held overnight in, or back to MIS on the day it was opened, before intraday
 * entries close.
 */
@Component
class ConversionCheck {

	private final BrokerRegistry brokers;
	private final IntradayHours intraday;
	private final Clock clock;

	ConversionCheck(BrokerRegistry brokers, IntradayHours intraday, Clock clock) {
		this.brokers = brokers;
		this.intraday = intraday;
		this.clock = clock;
	}

	/** Why {@code plan} cannot become {@code to} now (null: it can). */
	TradingException blocked(TradePlan plan, Product to, Instant now) {
		if (plan.getStatus() != PlanStatus.OPEN) {
			return new TradingException(TradingError.NOT_OPEN, "Only an open position can be converted; this one is "
					+ plan.getStatus() + ".");
		}
		if (plan.isLeg()) {
			return new TradingException(TradingError.STRATEGY_LEG, plan.getInstrument() + " is a leg of a strategy: its"
					+ " product changes only with the others.");
		}
		if (to == plan.getProduct()) {
			return new TradingException(TradingError.SAME_PRODUCT, "The position is " + to + " already.");
		}
		if (to != Product.MIS && plan.getProduct() != Product.MIS) {
			return new TradingException(TradingError.CONVERT_NOT_ALLOWED, "Only an intraday (MIS) position converts to "
					+ to + "; this one is " + plan.getProduct() + ".");
		}
		Broker broker = brokers.find(plan.getBrokerCode()).orElse(null);
		if (broker == null) {
			return new TradingException(TradingError.BROKER_NOT_AVAILABLE, plan.getBrokerCode() + " is not switched on here.");
		}
		Product overnight = broker.rules().defaultProduct(plan.getInstrument());
		if (to != Product.MIS && to != overnight) {
			return new TradingException(TradingError.CONVERT_NOT_ALLOWED, plan.getInstrument() + " is held overnight as "
					+ overnight + ", not " + to + ".");
		}
		OrderOptions options = OrderOptions.regular(to);
		Optional<String> refused = broker.profile().refusal(OrderType.LIMIT, options)
				.or(() -> broker.rules().refusal(plan.getInstrument(), OrderType.LIMIT, options));
		if (refused.isPresent()) {
			return new TradingException(TradingError.NOT_SUPPORTED_BY_BROKER, refused.get());
		}
		Intraday hours = intraday.on(plan.getBrokerCode(), plan.getInstrument(), now).orElse(null);
		if (to == Product.MIS) {
			Instant dayStart = LocalDate.ofInstant(now, clock.getZone()).atStartOfDay(clock.getZone()).toInstant();
			if (plan.getEntryFilledAt() == null || plan.getEntryFilledAt().isBefore(dayStart)) {
				return new TradingException(TradingError.CONVERT_NOT_ALLOWED, "Only a position opened today can become"
						+ " intraday (MIS).");
			}
			if (hours == null || !now.isBefore(hours.entriesUntil())) {
				return new TradingException(TradingError.CONVERT_TOO_LATE, "Intraday entries are closed for "
						+ plan.getInstrument() + " now, so it cannot become MIS.");
			}
		} else if (hours != null && !now.isBefore(hours.exitAt())) {
			return new TradingException(TradingError.CONVERT_TOO_LATE, "The intraday position is being squared off; it is"
					+ " too late to convert it.");
		}
		return null;
	}

	/** The products {@code plan} can be converted to now (none while it is closing or converting). */
	List<Product> targets(TradePlan plan, Instant now) {
		if (plan.isExitRequested() || plan.isConvertRequested()) {
			return List.of();
		}
		Product to = plan.getProduct() == Product.MIS
				? brokers.find(plan.getBrokerCode()).map(b -> b.rules().defaultProduct(plan.getInstrument())).orElse(null)
				: Product.MIS;
		return to != null && blocked(plan, to, now) == null ? List.of(to) : List.of();
	}
}
