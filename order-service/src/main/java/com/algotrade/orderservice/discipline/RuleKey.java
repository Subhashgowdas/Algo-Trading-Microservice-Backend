package com.algotrade.orderservice.discipline;

/** The settings the discipline engine reads, by their stored key. */
public enum RuleKey {

	RISK_PER_TRADE_PERCENT("risk.perTrade.percent"),
	DAILY_LOSS_SCOPE("risk.dailyLoss.scope"),
	DAILY_LOSS_PERCENT("risk.dailyLoss.percent"),
	WEEKLY_LOSS_PERCENT("risk.weeklyLoss.percent"),
	DEPLOYABLE_PERCENT("capital.deployable.percent"),
	MAX_POSITION_PERCENT("exposure.maxPosition.percent"),
	MAX_UTILIZATION_PERCENT("exposure.maxCapitalUtilization.percent"),
	MAX_OPEN_POSITIONS("exposure.maxOpenPositions"),
	MAX_SECTOR_PERCENT("exposure.maxSector.percent"),
	OPTION_PREMIUM_PERCENT("options.maxPremiumPerDay.percent"),
	UNDEFINED_RISK_ALLOWED("strategy.undefinedRisk.allowed"),
	MAX_ENTRIES_PER_DAY("behaviour.maxEntriesPerDay"),
	COOLDOWN_AFTER_LOSS_MINUTES("behaviour.cooldownAfterLoss.minutes"),
	CONSECUTIVE_LOSSES_STOP("behaviour.consecutiveLosses.stop"),
	REENTRY_MINUTES("behaviour.reentry.minutes"),
	MIN_REWARD_TO_RISK("plan.minRewardToRisk"),
	STOP_PLACEMENT_SECONDS("plan.stopPlacement.seconds"),
	STALE_PRICE_SECONDS("execution.stalePrice.seconds"),
	PRICE_BAND_PERCENT("execution.priceBand.percent");

	private final String key;

	RuleKey(String key) {
		this.key = key;
	}

	/** The key as the settings tables store it. */
	public String key() {
		return key;
	}
}
