package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import com.algotrade.orderservice.charges.ChargeRate.Component;
import com.algotrade.orderservice.trading.OrderSide;

/**
 * Works out one fill's charges from the rates in force. Pure: the same fill and rates always give
 * the same amounts.
 * <ul>
 *   <li>For each charge, one rate applies: of those for the fill's side (or BOTH), one for the fill's
 *       exchange wins over one for every exchange, then the newest.</li>
 *   <li>A charge is {@code value x percent + flat}, at most {@code cap}, to the paisa (half up). The
 *       value is quantity x price (for an option, its premium).</li>
 *   <li>GST is its percent of the charges marked taxable (brokerage, exchange, SEBI, IPFT).</li>
 *   <li>DP is charged only when {@code dpDue} (the first delivery sell of the scrip that day).</li>
 * </ul>
 */
public final class ChargesCalculator {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private ChargesCalculator() {}

	public record Breakdown(BigDecimal turnover, BigDecimal brokerage, BigDecimal stt, BigDecimal exchange,
			BigDecimal sebi, BigDecimal stamp, BigDecimal ipft, BigDecimal dp, BigDecimal gst, BigDecimal total,
			List<Long> rateIds) {

		/** Nothing charged. */
		public static final Breakdown NONE = new Breakdown(zero(), zero(), zero(), zero(), zero(), zero(), zero(), zero(),
				zero(), zero(), List.of());

		/** Both parts of one fill together (its delivery and intraday quantities). */
		public Breakdown plus(Breakdown o) {
			return new Breakdown(turnover.add(o.turnover), brokerage.add(o.brokerage), stt.add(o.stt),
					exchange.add(o.exchange), sebi.add(o.sebi), stamp.add(o.stamp), ipft.add(o.ipft), dp.add(o.dp),
					gst.add(o.gst), total.add(o.total), ids(rateIds, o.rateIds));
		}

		/** The same amounts for a turnover of {@code value}. */
		public Breakdown withTurnover(BigDecimal value) {
			return new Breakdown(value, brokerage, stt, exchange, sebi, stamp, ipft, dp, gst, total, rateIds);
		}

		/** What changes from {@code o} to this, item by item (the turnover is this one's). */
		public Breakdown minus(Breakdown o) {
			return new Breakdown(turnover, brokerage.subtract(o.brokerage), stt.subtract(o.stt),
					exchange.subtract(o.exchange), sebi.subtract(o.sebi), stamp.subtract(o.stamp), ipft.subtract(o.ipft),
					dp.subtract(o.dp), gst.subtract(o.gst), total.subtract(o.total), ids(rateIds, o.rateIds));
		}

		private static BigDecimal zero() {
			return BigDecimal.ZERO.setScale(2);
		}

		private static List<Long> ids(List<Long> a, List<Long> b) {
			return java.util.stream.Stream.concat(a.stream(), b.stream()).distinct().toList();
		}
	}

	/** The rate of each charge for a fill of {@code side} on {@code exchange}, from rows already in force. */
	public static Map<Component, ChargeRate> pick(List<ChargeRate> inForce, OrderSide side, String exchange) {
		Comparator<ChargeRate> best = Comparator
				.comparing((ChargeRate r) -> r.getExchange().equals(exchange) ? 1 : 0)
				.thenComparing(ChargeRate::getEffectiveFrom)
				.thenComparing(ChargeRate::getId, Comparator.nullsFirst(Comparator.naturalOrder()));
		Map<Component, ChargeRate> picked = new EnumMap<>(Component.class);
		for (ChargeRate r : inForce) {
			boolean sideFits = r.getSide() == ChargeRate.Side.BOTH || r.getSide().name().equals(side.name());
			boolean exchangeFits = r.getExchange().equals(exchange) || ChargeRate.ANY_EXCHANGE.equals(r.getExchange());
			if (sideFits && exchangeFits) {
				picked.merge(r.getComponent(), r, (a, b) -> best.compare(a, b) >= 0 ? a : b);
			}
		}
		return picked;
	}

	public static Breakdown calculate(Map<Component, ChargeRate> rates, int quantity, BigDecimal price, boolean dpDue) {
		return calculate(rates, quantity, price, dpDue, BigDecimal.ONE);
	}

	/**
	 * @param multiplier exchange units per quantity (MCX, CDS, BCD contracts): the value charged is quantity x
	 *                   price x multiplier. For an exercise ({@link Segment#OPT_EXERCISE}) {@code price} is the
	 *                   intrinsic value per unit.
	 */
	public static Breakdown calculate(Map<Component, ChargeRate> rates, int quantity, BigDecimal price, boolean dpDue,
			BigDecimal multiplier) {
		BigDecimal turnover = price.multiply(BigDecimal.valueOf(quantity)).multiply(multiplier)
				.setScale(2, RoundingMode.HALF_UP);
		Map<Component, BigDecimal> amounts = new EnumMap<>(Component.class);
		BigDecimal taxable = BigDecimal.ZERO;
		List<Long> used = new ArrayList<>();
		for (Component c : Component.values()) {
			ChargeRate r = rates.get(c);
			if (r == null || !c.onFill() || c == Component.GST || (c == Component.DP && !dpDue)) {
				continue;
			}
			BigDecimal amount = amount(r, turnover);
			amounts.put(c, amount);
			if (r.getId() != null) {
				used.add(r.getId());
			}
			if (r.isTaxable()) {
				taxable = taxable.add(amount);
			}
		}
		ChargeRate gstRate = rates.get(Component.GST);
		BigDecimal gst = BigDecimal.ZERO.setScale(2);
		if (gstRate != null) {
			gst = amount(gstRate, taxable);
			if (gstRate.getId() != null) {
				used.add(gstRate.getId());
			}
		}
		amounts.put(Component.GST, gst);
		BigDecimal total = amounts.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2);
		return new Breakdown(turnover, get(amounts, Component.BROKERAGE), get(amounts, Component.STT),
				get(amounts, Component.EXCHANGE), get(amounts, Component.SEBI), get(amounts, Component.STAMP),
				get(amounts, Component.IPFT), get(amounts, Component.DP), gst, total, List.copyOf(used));
	}

	/** What {@code rate} charges on {@code value}: its percent and its flat rupees, at most its cap, to the paisa. */
	static BigDecimal amount(ChargeRate rate, BigDecimal value) {
		BigDecimal amount = value.multiply(rate.getPercent()).divide(HUNDRED).add(rate.getFlat());
		return (rate.getCap() == null ? amount : amount.min(rate.getCap())).setScale(2, RoundingMode.HALF_UP);
	}

	private static BigDecimal get(Map<Component, BigDecimal> amounts, Component c) {
		return amounts.getOrDefault(c, BigDecimal.ZERO.setScale(2));
	}
}
