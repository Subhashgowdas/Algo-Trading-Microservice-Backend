package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Function;

/**
 * The settings that bind one trader at one broker, resolved (trader, then platform, then default)
 * and typed. Percentages are of deployable capital: live funds × {@code deployablePercent}.
 */
public record TradingRules(
		BigDecimal riskPerTradePercent,
		boolean dailyLossPerBroker,
		BigDecimal dailyLossPercent,
		BigDecimal weeklyLossPercent,
		BigDecimal deployablePercent,
		BigDecimal maxPositionPercent,
		int maxOpenPositions,
		int maxEntriesPerDay,
		int cooldownAfterLossMinutes,
		int consecutiveLossesStop,
		int reentryMinutes,
		BigDecimal minRewardToRisk,
		int stalePriceSeconds,
		BigDecimal priceBandPercent) {

	/** Every setting the engine needs: none may be empty (an admin sets them for each role). */
	public static final List<String> KEYS = List.of("risk.perTrade.percent", "risk.dailyLoss.scope",
			"risk.dailyLoss.percent", "risk.weeklyLoss.percent", "capital.deployable.percent",
			"exposure.maxPosition.percent", "exposure.maxOpenPositions", "behaviour.maxEntriesPerDay",
			"behaviour.cooldownAfterLoss.minutes", "behaviour.consecutiveLosses.stop", "behaviour.reentry.minutes",
			"plan.minRewardToRisk", "execution.stalePrice.seconds", "execution.priceBand.percent");

	/** @param valueOf a setting's resolved value by key; every one of {@link #KEYS} must be set */
	public static TradingRules from(Function<String, String> valueOf) {
		return new TradingRules(
				decimal(valueOf, "risk.perTrade.percent"),
				"PER_BROKER".equals(valueOf.apply("risk.dailyLoss.scope")),
				decimal(valueOf, "risk.dailyLoss.percent"),
				decimal(valueOf, "risk.weeklyLoss.percent"),
				decimal(valueOf, "capital.deployable.percent"),
				decimal(valueOf, "exposure.maxPosition.percent"),
				integer(valueOf, "exposure.maxOpenPositions"),
				integer(valueOf, "behaviour.maxEntriesPerDay"),
				integer(valueOf, "behaviour.cooldownAfterLoss.minutes"),
				integer(valueOf, "behaviour.consecutiveLosses.stop"),
				integer(valueOf, "behaviour.reentry.minutes"),
				decimal(valueOf, "plan.minRewardToRisk"),
				integer(valueOf, "execution.stalePrice.seconds"),
				decimal(valueOf, "execution.priceBand.percent"));
	}

	private static BigDecimal decimal(Function<String, String> valueOf, String key) {
		return new BigDecimal(required(valueOf, key));
	}

	private static int integer(Function<String, String> valueOf, String key) {
		return Integer.parseInt(required(valueOf, key));
	}

	private static String required(Function<String, String> valueOf, String key) {
		String value = valueOf.apply(key);
		if (value == null) {
			throw new IllegalStateException("Setting " + key + " has no value");
		}
		return value;
	}
}
