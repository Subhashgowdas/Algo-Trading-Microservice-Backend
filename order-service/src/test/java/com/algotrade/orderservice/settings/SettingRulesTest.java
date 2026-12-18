package com.algotrade.orderservice.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SettingRulesTest {

	@Test
	void decimalsAreStoredPlainAndWithinTheirRange() {
		assertThat(SettingRules.normalize(Defs.riskPerTrade(), " 2.50 ")).isEqualTo("2.5");
		assertThat(SettingRules.normalize(Defs.riskPerTrade(), "10")).isEqualTo("10");
		assertCode(() -> SettingRules.normalize(Defs.riskPerTrade(), "10.5"), "INVALID_VALUE");
		assertCode(() -> SettingRules.normalize(Defs.riskPerTrade(), "abc"), "INVALID_VALUE");
		assertCode(() -> SettingRules.normalize(Defs.riskPerTrade(), "1.23456"), "INVALID_VALUE");
	}

	@Test
	void integersBooleansAndChoices() {
		assertThat(SettingRules.normalize(Defs.cooldown(), "30")).isEqualTo("30");
		assertCode(() -> SettingRules.normalize(Defs.cooldown(), "2.5"), "INVALID_VALUE");
		assertThat(SettingRules.normalize(Defs.precommit(), "FALSE")).isEqualTo("false");
		assertCode(() -> SettingRules.normalize(Defs.precommit(), "yes"), "INVALID_VALUE");
		assertThat(SettingRules.normalize(Defs.dailyLossScope(), "per_broker")).isEqualTo("PER_BROKER");
		assertCode(() -> SettingRules.normalize(Defs.dailyLossScope(), "SOME"), "INVALID_VALUE");
	}

	@Test
	void thePlatformDefaultMustStayWithinTheGuardRail() {
		// A trader may take 0.5% risk per trade; the platform default may not go below 1%.
		String half = SettingRules.normalize(Defs.riskPerTrade(), "0.5");
		assertCode(() -> SettingRules.requireWithinGuard(Defs.riskPerTrade(), half), "OUTSIDE_GUARD_RAIL");
		assertCode(() -> SettingRules.requireWithinGuard(Defs.riskPerTrade(), "6"), "OUTSIDE_GUARD_RAIL");
		SettingRules.requireWithinGuard(Defs.riskPerTrade(), "1");
	}

	@Test
	void looseningFollowsTheSettingsDirection() {
		assertThat(SettingRules.loosens(Defs.riskPerTrade(), "2", "3")).isTrue();
		assertThat(SettingRules.loosens(Defs.riskPerTrade(), "2", "1.5")).isFalse();
		assertThat(SettingRules.loosens(Defs.cooldown(), "15", "5")).isTrue();
		assertThat(SettingRules.loosens(Defs.precommit(), "true", "false")).isTrue();
		assertThat(SettingRules.loosens(Defs.undefinedRisk(), "false", "true")).isTrue();
		assertThat(SettingRules.loosens(Defs.dailyLossScope(), "ALL_BROKERS", "PER_BROKER")).isFalse();
	}

	@Test
	void perBrokerScopesOnlyForBrokerSettings() {
		assertThat(SettingRules.scope(Defs.dailyLoss(), " zerodha ")).isEqualTo("ZERODHA");
		assertThat(SettingRules.scope(Defs.riskPerTrade(), null)).isEqualTo("*");
		assertCode(() -> SettingRules.scope(Defs.riskPerTrade(), "ZERODHA"), "SCOPE_NOT_ALLOWED");
		assertCode(() -> SettingRules.scope(Defs.dailyLoss(), "zerodha; drop"), "INVALID_BROKER");
	}

	static void assertCode(Runnable call, String code) {
		assertThatThrownBy(call::run).isInstanceOfSatisfying(SettingsException.class,
				ex -> assertThat(ex.getCode()).isEqualTo(code));
	}
}
