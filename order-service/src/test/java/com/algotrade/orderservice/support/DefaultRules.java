package com.algotrade.orderservice.support;

import java.util.HashMap;
import java.util.Map;

/** A full set of trading settings (what an admin might set for a role), as the engine reads them. */
public final class DefaultRules {

	public static final Map<String, String> VALUES = Map.ofEntries(
			Map.entry("risk.perTrade.percent", "2"),
			Map.entry("risk.dailyLoss.scope", "ALL_BROKERS"),
			Map.entry("risk.dailyLoss.percent", "3"),
			Map.entry("risk.weeklyLoss.percent", "6"),
			Map.entry("capital.deployable.percent", "80"),
			Map.entry("exposure.maxPosition.percent", "20"),
			Map.entry("exposure.maxCapitalUtilization.percent", "20"),
			Map.entry("exposure.maxOpenPositions", "5"),
			Map.entry("exposure.maxSector.percent", "40"),
			Map.entry("options.maxPremiumPerDay.percent", "5"),
			Map.entry("strategy.undefinedRisk.allowed", "true"),
			Map.entry("behaviour.maxEntriesPerDay", "6"),
			Map.entry("behaviour.cooldownAfterLoss.minutes", "15"),
			Map.entry("behaviour.consecutiveLosses.stop", "3"),
			Map.entry("behaviour.reentry.minutes", "30"),
			Map.entry("plan.minRewardToRisk", "1.5"),
			Map.entry("plan.stopPlacement.seconds", "5"),
			Map.entry("execution.stalePrice.seconds", "3"),
			Map.entry("execution.priceBand.percent", "2"));

	private DefaultRules() {}

	/** The same set with {@code changed} in place of theirs. */
	public static Map<String, String> with(Map<String, String> changed) {
		Map<String, String> values = new HashMap<>(VALUES);
		values.putAll(changed);
		return Map.copyOf(values);
	}

	/** The same set for futures and options, whose contracts are worth many times their margin. */
	public static Map<String, String> forDerivatives() {
		return with(Map.of("exposure.maxPosition.percent", "2000"));
	}
}
