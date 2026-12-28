package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.stream.Stream;

/**
 * What a strategy can lose, from the prices its legs are entered at.
 *
 * @param maxLoss the most it loses at expiry, wherever the underlying ends; null when nothing limits it: an option
 *                sold that no bought one covers
 * @param premium received for the legs (positive) or paid for them (negative)
 */
public record StrategyRisk(BigDecimal maxLoss, BigDecimal premium) {

	/**
	 * A leg that expires after the others is counted at its intrinsic value, the least it can be worth then, so
	 * the loss is never understated.
	 *
	 * @param legs each with its price
	 */
	public static StrategyRisk of(List<StrategyLeg> legs) {
		BigDecimal premium = legs.stream().map(leg -> leg.price().multiply(leg.signedUnits()).negate())
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		if (!covered(legs, true) || !covered(legs, false)) {
			return new StrategyRisk(null, money(premium));
		}
		// Between two strikes the result is a straight line, so its lowest point is at a strike, or at nothing;
		// above the highest one it cannot fall: every call sold is covered.
		BigDecimal worst = Stream.concat(Stream.of(BigDecimal.ZERO), legs.stream().map(StrategyLeg::strike))
				.map(settle -> premium.add(legs.stream().map(leg -> leg.worthAt(settle).multiply(leg.signedUnits()))
						.reduce(BigDecimal.ZERO, BigDecimal::add)))
				.min(BigDecimal::compareTo).orElse(BigDecimal.ZERO);
		return new StrategyRisk(money(worst.negate().max(BigDecimal.ZERO)), money(premium));
	}

	/** Whether the loss is limited whatever happens. */
	public boolean defined() {
		return maxLoss != null;
	}

	/** What the strategy risks with {@code stopLoss} (null: none); null when nothing limits it. */
	public BigDecimal with(BigDecimal stopLoss) {
		return limited(stopLoss, maxLoss);
	}

	/** The lower of two limits, either of which may be missing; null: no limit. */
	public static BigDecimal limited(BigDecimal stopLoss, BigDecimal maxLoss) {
		return stopLoss == null ? maxLoss : maxLoss == null ? stopLoss : stopLoss.min(maxLoss);
	}

	/** Whether every call (or put) sold has one bought that expires no earlier. */
	private static boolean covered(List<StrategyLeg> legs, boolean calls) {
		List<StrategyLeg> alike = legs.stream().filter(leg -> leg.call() == calls).toList();
		return alike.stream().filter(leg -> leg.side() == Side.SHORT).allMatch(sold -> alike.stream()
				.filter(leg -> !leg.expiry().isBefore(sold.expiry())).map(StrategyLeg::signedUnits)
				.reduce(BigDecimal.ZERO, BigDecimal::add).signum() >= 0);
	}

	private static BigDecimal money(BigDecimal amount) {
		return amount.setScale(2, RoundingMode.HALF_UP);
	}
}
