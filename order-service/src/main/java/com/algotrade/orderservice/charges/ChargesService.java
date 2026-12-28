package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.charges.ChargeRate.Component;
import com.algotrade.orderservice.charges.ChargesCalculator.Breakdown;
import com.algotrade.orderservice.charges.ExpirySettlement.Outcome;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.BrokerOrder;
import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.trading.InstrumentSnapshot;
import com.algotrade.orderservice.trading.SettlementType;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.TradePlan;

/**
 * The one charges engine, for paper and live alike: when an order fills, its brokerage, taxes and
 * fees are worked out with the rates in force at the fill ({@link ChargeRate}) and saved with it
 * ({@link FillCharge}), once. A live fill is priced with its broker's rates; a paper fill with the
 * rates of the broker the trader is logged in to, so paper pays what the same trade would live.
 * <p>
 * Shares bought and sold on the same day (CNC or MTF) are not delivered, and pay intraday charges,
 * as on a contract note. Each delivery fill meets the day's earlier opposite delivery fills of the
 * same scrip, product and account, oldest first: the quantity it meets is charged as intraday, the rest as
 * delivery. The earlier fills met were charged as delivery; each gets a {@link ChargeAdjustment}
 * (intraday minus delivery, at the rates of its own time), never a change to its row. DP is charged
 * once per scrip a day on a sell that takes shares out of the demat, and given back when the day's
 * buys meet every such sell.
 * <p>
 * A fill no rate covers (an unknown segment, or no rates kept for that broker) is saved as not
 * recorded, with why: its cost is unknown and is never guessed.
 * <p>
 * A future or option settled at expiry has no fill: its settlement is charged once, the same way
 * ({@link #settle}): an index option bought and exercised pays STT on its intrinsic value
 * ({@link Segment#OPT_EXERCISE}); one that expires worthless, is sold and assigned, or a future settled
 * in cash pays nothing more; shares delivered by a stock contract, and commodity or currency
 * settlements, are not modelled (not recorded).
 * <p>
 * Shares held with margin (MTF) also cost interest and pledge charges ({@link #recordHolding}).
 * <p>
 * Runs inside the fill's own transaction, on its side, under the trader's lock.
 */
@Service
public class ChargesService {

	/**
	 * What recording a fill gave.
	 *
	 * @param total       its own charges; null when not recorded
	 * @param adjustments the corrections of earlier fills it met (each on that fill's plan)
	 */
	public record Recorded(BigDecimal total, List<ChargeAdjustment> adjustments) {}

	/**
	 * What settling an expired plan gave.
	 *
	 * @param total   its charges; null when not recorded
	 * @param outcome what the exchange did with it
	 * @param note    why it costs what it does, or why it is not recorded
	 */
	public record Settled(BigDecimal total, Outcome outcome, String note) {}

	private final ChargeRateBook rates;
	private final FillChargeRepository fills;
	private final ChargeAdjustmentRepository adjustments;
	private final ExpirySettlementRepository settlements;
	private final HoldingCosts holding;
	private final BrokerRegistry brokers;
	private final ZoneId zone;
	private final Clock clock;

	public ChargesService(ChargeRateBook rates, FillChargeRepository fills, ChargeAdjustmentRepository adjustments,
			ExpirySettlementRepository settlements, HoldingCosts holding, BrokerRegistry brokers, TradingProperties trading,
			Clock clock) {
		this.rates = rates;
		this.fills = fills;
		this.adjustments = adjustments;
		this.settlements = settlements;
		this.holding = holding;
		this.brokers = brokers;
		this.zone = trading.zone();
		this.clock = clock;
	}

	/** Records a filled order's charges with units of 1 (see {@link #record(BrokerOrder, BigDecimal)}). */
	public Recorded record(BrokerOrder order) {
		return record(order, BigDecimal.ONE);
	}

	/**
	 * Records a filled order's charges (a second call for the same order gives the first total, nothing more).
	 *
	 * @param multiplier exchange units per quantity, as its plan was decided (MCX, CDS, BCD; 1 otherwise)
	 */
	public Recorded record(BrokerOrder order, BigDecimal multiplier) {
		BigDecimal units = multiplier == null ? BigDecimal.ONE : multiplier;
		Optional<FillCharge> done = fills.findByOrderId(order.getId());
		if (done.isPresent()) {
			return new Recorded(done.get().getTotal(), List.of());
		}
		Instant now = clock.instant();
		Instant at = order.getFilledAt() != null ? order.getFilledAt() : now;
		BigDecimal price = order.getFillPrice();
		String ratesBroker = brokers.marketCode(order.getBrokerCode(), order.getUserId());
		Segment segment = Segment.of(order.getInstrument(), order.getProduct());
		String why = null;
		if (price == null) {
			why = "The fill has no price.";
		} else if (ratesBroker == null) {
			why = "Paper has no price feed broker (app.paper.price-feed), so no rates price its fills.";
		} else if (segment == null) {
			why = "No charge segment for " + order.getInstrument() + ".";
		} else if (segment.isDelivery()) {
			return delivery(order, segment, ratesBroker, price, at, now);
		}
		if (why == null) {
			Map<Component, ChargeRate> picked = rates(ratesBroker, segment, at, order.getSide(), order.getInstrument());
			if (!picked.isEmpty()) {
				Breakdown b = ChargesCalculator.calculate(picked, order.getQuantity(), price, false, units);
				fills.save(FillCharge.recorded(order, ratesBroker, segment, price, b, 0, null, at, now).multiplied(units));
				return new Recorded(b.total(), List.of());
			}
			why = noRates(ratesBroker, segment, at);
		}
		fills.save(FillCharge.notRecorded(order, ratesBroker, segment, price == null ? BigDecimal.ZERO : price,
				turnover(price, order.getQuantity()).multiply(units).setScale(2, RoundingMode.HALF_UP), 0, why, at, now)
				.multiplied(units));
		return new Recorded(null, List.of());
	}

	/**
	 * Records what holding the plan's shares has cost by now and was not recorded yet: MTF interest and pledge
	 * charges ({@link HoldingCosts}). Nothing for any other product.
	 */
	public List<HoldingCost> recordHolding(TradePlan plan) {
		return holding.recordDue(plan);
	}

	public List<HoldingCost> holdingOfPlan(long planId) {
		return holding.ofPlan(planId);
	}

	public List<FillCharge> ofPlan(long planId) {
		return fills.findByPlanIdOrderById(planId);
	}

	public List<ChargeAdjustment> adjustmentsOfPlan(long planId) {
		return adjustments.findByPlanIdOrderById(planId);
	}

	public Optional<ExpirySettlement> settlementOfPlan(long planId) {
		return settlements.findByPlanId(planId);
	}

	/** The shares the user's expired stock contracts delivered, the newest first. */
	public List<DeliveryView> deliveries(long userId) {
		return settlements.findByUserIdAndOutcomeOrderByIdDesc(userId, Outcome.DELIVERED).stream().map(DeliveryView::of).toList();
	}

	// ---------------------------------------------------------------- settled at expiry

	/**
	 * Records how an open plan's contract settled at expiry and what that cost (a second call for the
	 * same plan gives the first, nothing more). Runs in the settlement's transaction, under the lock.
	 *
	 * @param snapshot the contract as the plan kept it when it was made
	 * @param price    the close it settled on, and where that came from
	 * @param type     how it settled (PHYSICAL: the shares are delivered); null when not known
	 * @param value    what one unit closed at (an option's intrinsic value, a future's price)
	 * @param pnl      the plan's profit at that, before charges
	 */
	public Settled settle(TradePlan plan, InstrumentSnapshot snapshot, SettlementPrice price, SettlementType type,
			BigDecimal value, BigDecimal pnl, boolean manual) {
		Optional<ExpirySettlement> done = settlements.findByPlanId(plan.getId());
		if (done.isPresent()) {
			return new Settled(done.get().getTotal(), done.get().getOutcome(), done.get().getNote());
		}
		Instant now = clock.instant();
		Segment segment = Segment.of(plan.getInstrument(), plan.getProduct());
		boolean cashMarket = segment == Segment.FUT || segment == Segment.OPT;
		Outcome outcome = snapshot.isOption() && value.signum() == 0 ? Outcome.WORTHLESS
				: !cashMarket ? Outcome.SETTLED
				: type == SettlementType.PHYSICAL ? Outcome.DELIVERED
				: !snapshot.isOption() ? Outcome.SETTLED
				: plan.getSide() == Side.LONG ? Outcome.EXERCISED : Outcome.ASSIGNED;
		String ratesBroker = brokers.marketCode(plan.getBrokerCode(), plan.getUserId());
		ExpirySettlement.Settled s = new ExpirySettlement.Settled(plan.getId(), plan.getUserId(), plan.getBrokerCode(),
				ratesBroker, plan.getInstrument(), plan.getSide(), snapshot, type, price, plan.getEntryFillPrice(), value,
				plan.getQuantity(), plan.units(), pnl, outcome, manual);
		ExpirySettlement saved = switch (outcome) {
			case WORTHLESS -> ExpirySettlement.charged(s, Breakdown.NONE, "Expired out of the money: worth nothing,"
					+ " nothing more to pay.", now);
			case ASSIGNED -> ExpirySettlement.charged(s, Breakdown.NONE, "A sold option assigned at expiry: its intrinsic"
					+ " value is paid out in cash; no more STT (it was paid on the sale).", now);
			case SETTLED -> cashMarket
					? ExpirySettlement.charged(s, Breakdown.NONE, "A future settled in cash at expiry: no charges on the"
							+ " settlement.", now)
					: ExpirySettlement.notRecorded(s, "Settlement charges of " + Segment.exchangeOf(plan.getInstrument())
							+ " contracts are not modelled: see the contract note.", now);
			case DELIVERED -> ExpirySettlement.notRecorded(s, "The shares are delivered: delivery charges (STT on the"
					+ " delivered value, stamp duty, DP) are on the contract note and not modelled here.", now);
			case EXERCISED -> exercised(s, ratesBroker, plan.getInstrument(), now);
		};
		settlements.save(saved);
		return new Settled(saved.getTotal(), outcome, saved.getNote());
	}

	/** An index option bought and exercised: STT (and whatever else is kept) on its intrinsic value. */
	private ExpirySettlement exercised(ExpirySettlement.Settled s, String ratesBroker, String instrument, Instant now) {
		if (ratesBroker == null) {
			return ExpirySettlement.notRecorded(s, "Paper has no price feed broker (app.paper.price-feed), so no rates"
					+ " price its exercise.", now);
		}
		Map<Component, ChargeRate> picked = rates(ratesBroker, Segment.OPT_EXERCISE, now, OrderSide.BUY, instrument);
		if (picked.isEmpty()) {
			return ExpirySettlement.notRecorded(s, noRates(ratesBroker, Segment.OPT_EXERCISE, now), now);
		}
		Breakdown b = ChargesCalculator.calculate(picked, s.quantity(), s.value(), false, s.multiplier());
		return ExpirySettlement.charged(s, b, "Exercised in the money: charged on its intrinsic value.", now);
	}

	// ---------------------------------------------------------------- delivery: netted per scrip and day

	/** @param segment EQ_DELIVERY or EQ_MTF: whose rates the delivered part pays */
	private Recorded delivery(BrokerOrder order, Segment segment, String ratesBroker, BigDecimal price, Instant at,
			Instant now) {
		LocalDate day = LocalDate.ofInstant(at, zone);
		List<FillCharge> dayFills = fills.scripDay(order.getUserId(), order.getBrokerCode(), order.getInstrument(),
				day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant()).stream()
				.filter(f -> f.getSegment() == segment).toList();
		Map<Long, Integer> matched = new HashMap<>();
		Map<Long, BigDecimal> dpOf = new LinkedHashMap<>();
		for (FillCharge f : dayFills) {
			matched.put(f.getOrderId(), f.getIntradayQuantity());
			dpOf.put(f.getOrderId(), f.getDpCharge());
		}
		if (!dayFills.isEmpty()) {
			for (ChargeAdjustment a : adjustments.findByOrderIdInOrderById(matched.keySet())) {
				matched.merge(a.getOrderId(), a.getQuantity(), Integer::sum);
				dpOf.merge(a.getOrderId(), a.getDpCharge(), BigDecimal::add);
			}
		}

		// meet the day's opposite fills still open, oldest first
		int left = order.getQuantity();
		Map<Long, Integer> met = new LinkedHashMap<>();
		for (FillCharge f : dayFills) {
			int open = f.getQuantity() - matched.get(f.getOrderId());
			if (f.getSide() != order.getSide() && open > 0 && left > 0) {
				int take = Math.min(open, left);
				met.put(f.getOrderId(), take);
				left -= take;
			}
		}
		int intraday = order.getQuantity() - left;
		int delivered = left;

		// DP: once per scrip a day while shares leave the demat; given back when none do
		BigDecimal dpTaken = dpOf.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
		int sellsLeft = order.getSide() == OrderSide.SELL ? delivered : 0;
		for (FillCharge f : dayFills) {
			if (f.getSide() == OrderSide.SELL) {
				sellsLeft += f.getQuantity() - matched.get(f.getOrderId()) - met.getOrDefault(f.getOrderId(), 0);
			}
		}
		boolean dpDue = order.getSide() == OrderSide.SELL && delivered > 0 && dpTaken.signum() == 0;
		Long dpHolder = null;
		if (order.getSide() == OrderSide.BUY && sellsLeft == 0 && dpTaken.signum() > 0) {
			for (var e : dpOf.entrySet()) {
				if (e.getValue().signum() > 0) {
					dpHolder = e.getKey();
				}
			}
		}

		// this fill: its delivered part at delivery rates, its intraday part at intraday rates
		Map<Component, ChargeRate> deliveryRates = rates(ratesBroker, segment, at, order.getSide(), order.getInstrument());
		Map<Component, ChargeRate> intradayRates = intraday == 0 ? Map.of()
				: sameDay(ratesBroker, segment, at, order.getSide(), order.getInstrument());
		String why = delivered > 0 && deliveryRates.isEmpty() ? noRates(ratesBroker, segment, at)
				: intraday > 0 && intradayRates.isEmpty() ? noRates(ratesBroker, Segment.EQ_INTRADAY, at) : null;
		String note = intraday == 0 ? null
				: intraday + " of " + order.getQuantity() + " charged as intraday: "
						+ (order.getSide() == OrderSide.SELL ? "bought" : "sold") + " the same day.";
		FillCharge mine;
		if (why != null) {
			mine = FillCharge.notRecorded(order, ratesBroker, segment, price,
					turnover(price, order.getQuantity()), intraday, why, at, now);
		} else {
			Breakdown b = (delivered > 0 ? ChargesCalculator.calculate(deliveryRates, delivered, price, dpDue)
					: Breakdown.NONE)
					.plus(intraday > 0 ? ChargesCalculator.calculate(intradayRates, intraday, price, false) : Breakdown.NONE);
			mine = FillCharge.recorded(order, ratesBroker, segment, price, b, intraday, note, at, now);
		}
		fills.save(mine);

		// the earlier fills it met, and the DP given back
		Set<Long> touched = new LinkedHashSet<>(met.keySet());
		if (dpHolder != null) {
			touched.add(dpHolder);
		}
		List<ChargeAdjustment> made = new ArrayList<>();
		for (FillCharge f : dayFills) {
			if (touched.contains(f.getOrderId())) {
				boolean dpBack = java.util.Objects.equals(dpHolder, f.getOrderId());
				made.add(adjustments.save(adjust(f, order.getId(), met.getOrDefault(f.getOrderId(), 0), dpBack, at, now)));
			}
		}
		return new Recorded(mine.getTotal(), made);
	}

	/**
	 * The correction of {@code f}: {@code quantity} of it now intraday (intraday charges minus the
	 * delivery charges it paid, at the rates of its own time), and when {@code dpBack} its DP charge
	 * (and the GST on it) given back.
	 */
	private ChargeAdjustment adjust(FillCharge f, long causedBy, int quantity, boolean dpBack, Instant at, Instant now) {
		BigDecimal value = turnover(f.getPrice(), quantity);
		String note = (quantity == 0 ? "" : quantity + (f.getSide() == OrderSide.BUY ? " bought" : " sold")
				+ " were " + (f.getSide() == OrderSide.BUY ? "sold" : "bought") + " the same day: intraday, not delivery.")
				+ (dpBack ? (quantity == 0 ? "" : " ") + "No shares left the demat that day: DP given back." : "");
		if (!f.isRecorded()) {
			return ChargeAdjustment.notRecorded(f, causedBy, quantity, value,
					"Its own charges were not recorded. " + note, at, now);
		}
		Instant then = f.getFilledAt();
		Map<Component, ChargeRate> delivery = rates(f.getRatesBroker(), f.getSegment(), then, f.getSide(), f.getInstrument());
		Breakdown change = Breakdown.NONE;
		if (quantity > 0) {
			Map<Component, ChargeRate> intraday = sameDay(f.getRatesBroker(), f.getSegment(), then, f.getSide(),
					f.getInstrument());
			if (intraday.isEmpty() || delivery.isEmpty()) {
				return ChargeAdjustment.notRecorded(f, causedBy, quantity, value,
						noRates(f.getRatesBroker(), intraday.isEmpty() ? Segment.EQ_INTRADAY : f.getSegment(), then),
						at, now);
			}
			change = ChargesCalculator.calculate(intraday, quantity, f.getPrice(), false)
					.minus(ChargesCalculator.calculate(delivery, quantity, f.getPrice(), false));
		}
		if (dpBack) {
			Breakdown without = ChargesCalculator.calculate(delivery, f.getQuantity(), f.getPrice(), false);
			Breakdown with = ChargesCalculator.calculate(delivery, f.getQuantity(), f.getPrice(), true);
			change = change.plus(without.minus(with));
		}
		return ChargeAdjustment.recorded(f, causedBy, quantity, change.withTurnover(value), note, at, now);
	}

	// ---------------------------------------------------------------- rates

	private Map<Component, ChargeRate> rates(String broker, Segment segment, Instant at, OrderSide side,
			String instrument) {
		return rates.inForce(broker, segment, at, side, Segment.exchangeOf(instrument));
	}

	private Map<Component, ChargeRate> sameDay(String broker, Segment segment, Instant at, OrderSide side,
			String instrument) {
		return rates.sameDay(broker, segment, at, side, Segment.exchangeOf(instrument));
	}

	private static String noRates(String broker, Segment segment, Instant at) {
		return "No " + broker + " rates for " + segment + " at " + at + ": an admin adds them in charge rates.";
	}

	private static BigDecimal turnover(BigDecimal price, int quantity) {
		return price == null ? BigDecimal.ZERO.setScale(2)
				: price.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
	}
}
