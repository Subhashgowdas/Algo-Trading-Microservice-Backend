package com.algotrade.orderservice.settings;

import java.math.BigDecimal;

/** Setting definitions as V1 seeds them, for tests. */
final class Defs {

	private Defs() {}

	static SettingDefinition riskPerTrade() {
		return new SettingDefinition("risk.perTrade.percent", Category.RISK, ValueType.DECIMAL, null,
				new BigDecimal("0.1"), new BigDecimal("10"), new BigDecimal("1"), new BigDecimal("5"), "2",
				ScopeType.GLOBAL, true, Loosening.UP);
	}

	static SettingDefinition dailyLoss() {
		return new SettingDefinition("risk.dailyLoss.percent", Category.RISK, ValueType.DECIMAL, null,
				new BigDecimal("0.5"), new BigDecimal("20"), null, new BigDecimal("10"), "3", ScopeType.BROKER, true,
				Loosening.UP);
	}

	static SettingDefinition dailyLossScope() {
		return new SettingDefinition("risk.dailyLoss.scope", Category.RISK, ValueType.CHOICE,
				"ALL_BROKERS,PER_BROKER", null, null, null, null, "ALL_BROKERS", ScopeType.GLOBAL, true,
				Loosening.NONE);
	}

	static SettingDefinition cooldown() {
		return new SettingDefinition("behaviour.cooldownAfterLoss.minutes", Category.BEHAVIOUR, ValueType.INTEGER,
				null, BigDecimal.ZERO, new BigDecimal("240"), null, null, "15", ScopeType.GLOBAL, true, Loosening.DOWN);
	}

	static SettingDefinition precommit() {
		return new SettingDefinition(SettingsService.PRECOMMIT, Category.BEHAVIOUR, ValueType.BOOLEAN, null, null,
				null, null, null, "true", ScopeType.GLOBAL, false, Loosening.DOWN);
	}

	static SettingDefinition undefinedRisk() {
		return new SettingDefinition("strategy.undefinedRisk.allowed", Category.STRATEGY, ValueType.BOOLEAN, null,
				null, null, null, null, "true", ScopeType.GLOBAL, true, Loosening.UP);
	}
}
