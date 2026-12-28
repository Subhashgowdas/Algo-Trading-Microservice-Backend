package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.function.Function;
import java.util.List;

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
		BigDecimal maxUtilizationPercent,
		int maxOpenPositions,
		BigDecimal maxSectorPercent,
		BigDecimal optionPremiumPercent,
		boolean undefinedRiskAllowed,
		int maxEntriesPerDay,
		int cooldownAfterLossMinutes,
		int consecutiveLossesStop,
		int reentryMinutes,
		BigDecimal minRewardToRisk,
		int stopPlacementSeconds,
		int stalePriceSeconds,
		BigDecimal priceBandPercent) {

	/** Every setting the engine needs: none may be empty (an admin sets them for each role). */
	public static final List<String> KEYS = Arrays.stream(RuleKey.values()).map(RuleKey::key).toList();

	/** @param valueOf a setting's resolved value by key; every one of {@link #KEYS} must be set */
	public static TradingRules from(Function<String, String> valueOf) {
		return new TradingRules(
				decimal(valueOf, RuleKey.RISK_PER_TRADE_PERCENT),
				DailyLossScope.PER_BROKER.name().equals(valueOf.apply(RuleKey.DAILY_LOSS_SCOPE.key())),
				decimal(valueOf, RuleKey.DAILY_LOSS_PERCENT),
				decimal(valueOf, RuleKey.WEEKLY_LOSS_PERCENT),
				decimal(valueOf, RuleKey.DEPLOYABLE_PERCENT),
				decimal(valueOf, RuleKey.MAX_POSITION_PERCENT),
				decimal(valueOf, RuleKey.MAX_UTILIZATION_PERCENT),
				integer(valueOf, RuleKey.MAX_OPEN_POSITIONS),
				decimal(valueOf, RuleKey.MAX_SECTOR_PERCENT),
				decimal(valueOf, RuleKey.OPTION_PREMIUM_PERCENT),
				Boolean.parseBoolean(required(valueOf, RuleKey.UNDEFINED_RISK_ALLOWED)),
				integer(valueOf, RuleKey.MAX_ENTRIES_PER_DAY),
				integer(valueOf, RuleKey.COOLDOWN_AFTER_LOSS_MINUTES),
				integer(valueOf, RuleKey.CONSECUTIVE_LOSSES_STOP),
				integer(valueOf, RuleKey.REENTRY_MINUTES),
				decimal(valueOf, RuleKey.MIN_REWARD_TO_RISK),
				integer(valueOf, RuleKey.STOP_PLACEMENT_SECONDS),
				integer(valueOf, RuleKey.STALE_PRICE_SECONDS),
				decimal(valueOf, RuleKey.PRICE_BAND_PERCENT));
	}

	private static BigDecimal decimal(Function<String, String> valueOf, RuleKey key) {
		return new BigDecimal(required(valueOf, key));
	}

	private static int integer(Function<String, String> valueOf, RuleKey key) {
		return Integer.parseInt(required(valueOf, key));
	}

	private static String required(Function<String, String> valueOf, RuleKey key) {
		String value = valueOf.apply(key.key());
		if (value == null) {
			throw new IllegalStateException("Setting " + key.key() + " has no value");
		}
		return value;
	}
}
