package com.algotrade.orderservice.settings;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.mode.TradingMode;

class SettingsSnapshotTest {

	private static final Instant NOW = Instant.parse("2026-12-17T06:00:00Z");
	private static final Instant EARLIER = NOW.minusSeconds(3600);
	private static final Instant TOMORROW = NOW.plusSeconds(86_400);
	private static final Set<String> TRADER = Set.of("ROLE_TRADER");

	private static SettingValue forRole(String role, String key, String scope, String value) {
		return SettingValue.role(role, key, scope, value, EARLIER, 1, null, EARLIER);
	}

	@Test
	void nothingSetMeansEmptyNotABuiltInValue() {
		var resolved = SettingsSnapshot.of(List.of(), NOW).forTrader(Defs.riskPerTrade(), "*", TRADER, TradingMode.LIVE);

		assertThat(resolved).isEqualTo(SettingsSnapshot.Resolved.NONE);
	}

	@Test
	void traderBeatsTheirRole() {
		var role = forRole("ROLE_TRADER", "risk.perTrade.percent", "*", "1.5");
		var own = SettingValue.user(7, TradingMode.LIVE, "risk.perTrade.percent", "*", "1", EARLIER, null, EARLIER);

		var roleOnly = SettingsSnapshot.of(List.of(role), NOW).forTrader(Defs.riskPerTrade(), "*", TRADER, TradingMode.LIVE);
		assertThat(roleOnly.value()).isEqualTo("1.5");
		assertThat(roleOnly.source()).isEqualTo(Source.ROLE);
		assertThat(roleOnly.sourceRole()).isEqualTo("ROLE_TRADER");

		var both = SettingsSnapshot.of(List.of(role, own), NOW).forTrader(Defs.riskPerTrade(), "*", TRADER, TradingMode.LIVE);
		assertThat(both.value()).isEqualTo("1");
		assertThat(both.source()).isEqualTo(Source.USER);
	}

	@Test
	void anotherRolesValueDoesNotApply() {
		var user = forRole("ROLE_USER", "risk.perTrade.percent", "*", "1");

		assertThat(SettingsSnapshot.of(List.of(user), NOW).forTrader(Defs.riskPerTrade(), "*", TRADER, TradingMode.LIVE).value())
				.isNull();
	}

	@Test
	void withSeveralRolesTheStrictestValueBinds() {
		var trader = forRole("ROLE_TRADER", "risk.perTrade.percent", "*", "2");
		var user = forRole("ROLE_USER", "risk.perTrade.percent", "*", "1");
		var traderCooldown = forRole("ROLE_TRADER", "behaviour.cooldownAfterLoss.minutes", "*", "15");
		var userCooldown = forRole("ROLE_USER", "behaviour.cooldownAfterLoss.minutes", "*", "30");
		var snapshot = SettingsSnapshot.of(List.of(trader, user, traderCooldown, userCooldown), NOW);
		var both = Set.of("ROLE_TRADER", "ROLE_USER");

		// risk: lower is stricter; cooldown: longer is stricter
		assertThat(snapshot.forTrader(Defs.riskPerTrade(), "*", both, TradingMode.LIVE).value()).isEqualTo("1");
		assertThat(snapshot.forTrader(Defs.cooldown(), "*", both, TradingMode.LIVE).value()).isEqualTo("30");
	}

	@Test
	void aLockedSettingIgnoresTheTradersValue() {
		var role = forRole("ROLE_TRADER", SettingsService.PRECOMMIT, "*", "true");
		var own = SettingValue.user(7, TradingMode.LIVE, SettingsService.PRECOMMIT, "*", "false", EARLIER, null, EARLIER);

		assertThat(SettingsSnapshot.of(List.of(role, own), NOW).forTrader(Defs.precommit(), "*", TRADER, TradingMode.LIVE).value())
				.isEqualTo("true");
	}

	@Test
	void perBrokerValuesFallBackToAllBrokersThenToTheRole() {
		var roleAll = forRole("ROLE_TRADER", "risk.dailyLoss.percent", "*", "4");
		var roleFyers = forRole("ROLE_TRADER", "risk.dailyLoss.percent", "FYERS", "2");
		var ownZerodha = SettingValue.user(7, TradingMode.LIVE, "risk.dailyLoss.percent", "ZERODHA", "1", EARLIER, null, EARLIER);
		var snapshot = SettingsSnapshot.of(List.of(roleAll, roleFyers, ownZerodha), NOW);

		assertThat(snapshot.forTrader(Defs.dailyLoss(), "ZERODHA", TRADER, TradingMode.LIVE).value()).isEqualTo("1");
		assertThat(snapshot.forTrader(Defs.dailyLoss(), "FYERS", TRADER, TradingMode.LIVE).value()).isEqualTo("2");
		var upstox = snapshot.forTrader(Defs.dailyLoss(), "UPSTOX", TRADER, TradingMode.LIVE);
		assertThat(upstox.value()).isEqualTo("4");
		assertThat(upstox.sourceScope()).isEqualTo("*");
	}

	@Test
	void aClearedValueFallsBackToTheRole() {
		var role = forRole("ROLE_TRADER", "risk.perTrade.percent", "*", "2");
		var set = SettingValue.user(7, TradingMode.LIVE, "risk.perTrade.percent", "*", "1", EARLIER, null, EARLIER);
		var cleared = SettingValue.user(7, TradingMode.LIVE, "risk.perTrade.percent", "*", null, EARLIER, null, EARLIER);

		var resolved = SettingsSnapshot.of(List.of(role, set, cleared), NOW).forTrader(Defs.riskPerTrade(), "*", TRADER, TradingMode.LIVE);
		assertThat(resolved.source()).isEqualTo(Source.ROLE);
		assertThat(resolved.value()).isEqualTo("2");
	}

	@Test
	void aFutureChangeIsPendingUntilItsTime() {
		var current = SettingValue.user(7, TradingMode.LIVE, "risk.perTrade.percent", "*", "1", EARLIER, null, EARLIER);
		var looser = SettingValue.user(7, TradingMode.LIVE, "risk.perTrade.percent", "*", "3", TOMORROW, null, NOW);

		var today = SettingsSnapshot.of(List.of(current, looser), NOW);
		assertThat(today.forTrader(Defs.riskPerTrade(), "*", TRADER, TradingMode.LIVE).value()).isEqualTo("1");
		assertThat(today.user(TradingMode.LIVE, "risk.perTrade.percent", "*").pending().value()).isEqualTo("3");

		var tomorrow = SettingsSnapshot.of(List.of(current, looser), TOMORROW);
		assertThat(tomorrow.forTrader(Defs.riskPerTrade(), "*", TRADER, TradingMode.LIVE).value()).isEqualTo("3");
		assertThat(tomorrow.user(TradingMode.LIVE, "risk.perTrade.percent", "*").pending()).isNull();
	}

	@Test
	void aLaterImmediateChangeCancelsAPendingOne() {
		var looser = SettingValue.user(7, TradingMode.LIVE, "risk.perTrade.percent", "*", "3", TOMORROW, null, EARLIER);
		var stricter = SettingValue.user(7, TradingMode.LIVE, "risk.perTrade.percent", "*", "1", NOW, null, NOW);

		var later = SettingsSnapshot.of(List.of(looser, stricter), TOMORROW.plusSeconds(60));
		assertThat(later.forTrader(Defs.riskPerTrade(), "*", TRADER, TradingMode.LIVE).value()).isEqualTo("1");
		assertThat(later.user(TradingMode.LIVE, "risk.perTrade.percent", "*").pending()).isNull();
	}
}
