package com.algotrade.orderservice.settings;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

class SettingsSnapshotTest {

	private static final Instant NOW = Instant.parse("2026-12-17T06:00:00Z");
	private static final Instant EARLIER = NOW.minusSeconds(3600);
	private static final Instant TOMORROW = NOW.plusSeconds(86_400);

	@Test
	void theProductDefaultAppliesWhenNobodySetAnything() {
		var resolved = SettingsSnapshot.of(List.of(), NOW).forTrader(Defs.riskPerTrade(), "*");

		assertThat(resolved.value()).isEqualTo("2");
		assertThat(resolved.source()).isEqualTo(Source.DEFAULT);
	}

	@Test
	void traderBeatsPlatformBeatsDefault() {
		var platform = SettingValue.platform("risk.perTrade.percent", "*", "1.5", EARLIER, 1, null, EARLIER);
		var own = SettingValue.user(7, "risk.perTrade.percent", "*", "1", EARLIER, null, EARLIER);

		assertThat(SettingsSnapshot.of(List.of(platform), NOW).forTrader(Defs.riskPerTrade(), "*").value())
				.isEqualTo("1.5");
		var both = SettingsSnapshot.of(List.of(platform, own), NOW).forTrader(Defs.riskPerTrade(), "*");
		assertThat(both.value()).isEqualTo("1");
		assertThat(both.source()).isEqualTo(Source.USER);
	}

	@Test
	void aLockedSettingIgnoresTheTradersValue() {
		var own = SettingValue.user(7, SettingsService.PRECOMMIT, "*", "false", EARLIER, null, EARLIER);

		assertThat(SettingsSnapshot.of(List.of(own), NOW).forTrader(Defs.precommit(), "*").value()).isEqualTo("true");
	}

	@Test
	void perBrokerValuesFallBackToAllBrokersThenToThePlatform() {
		var platformAll = SettingValue.platform("risk.dailyLoss.percent", "*", "4", EARLIER, 1, null, EARLIER);
		var platformFyers = SettingValue.platform("risk.dailyLoss.percent", "FYERS", "2", EARLIER, 1, null, EARLIER);
		var ownZerodha = SettingValue.user(7, "risk.dailyLoss.percent", "ZERODHA", "1", EARLIER, null, EARLIER);
		var snapshot = SettingsSnapshot.of(List.of(platformAll, platformFyers, ownZerodha), NOW);

		assertThat(snapshot.forTrader(Defs.dailyLoss(), "ZERODHA").value()).isEqualTo("1");
		assertThat(snapshot.forTrader(Defs.dailyLoss(), "FYERS").value()).isEqualTo("2");
		var upstox = snapshot.forTrader(Defs.dailyLoss(), "UPSTOX");
		assertThat(upstox.value()).isEqualTo("4");
		assertThat(upstox.sourceScope()).isEqualTo("*");
	}

	@Test
	void aClearedValueFallsBack() {
		var set = SettingValue.user(7, "risk.perTrade.percent", "*", "1", EARLIER, null, EARLIER);
		var cleared = SettingValue.user(7, "risk.perTrade.percent", "*", null, EARLIER, null, EARLIER);

		assertThat(SettingsSnapshot.of(List.of(set, cleared), NOW).forTrader(Defs.riskPerTrade(), "*").source())
				.isEqualTo(Source.DEFAULT);
	}

	@Test
	void aFutureChangeIsPendingUntilItsTime() {
		var current = SettingValue.user(7, "risk.perTrade.percent", "*", "1", EARLIER, null, EARLIER);
		var looser = SettingValue.user(7, "risk.perTrade.percent", "*", "3", TOMORROW, null, NOW);

		var today = SettingsSnapshot.of(List.of(current, looser), NOW);
		assertThat(today.forTrader(Defs.riskPerTrade(), "*").value()).isEqualTo("1");
		assertThat(today.user("risk.perTrade.percent", "*").pending().value()).isEqualTo("3");

		var tomorrow = SettingsSnapshot.of(List.of(current, looser), TOMORROW);
		assertThat(tomorrow.forTrader(Defs.riskPerTrade(), "*").value()).isEqualTo("3");
		assertThat(tomorrow.user("risk.perTrade.percent", "*").pending()).isNull();
	}

	@Test
	void aLaterImmediateChangeCancelsAPendingOne() {
		var looser = SettingValue.user(7, "risk.perTrade.percent", "*", "3", TOMORROW, null, EARLIER);
		var stricter = SettingValue.user(7, "risk.perTrade.percent", "*", "1", NOW, null, NOW);

		var later = SettingsSnapshot.of(List.of(looser, stricter), TOMORROW.plusSeconds(60));
		assertThat(later.forTrader(Defs.riskPerTrade(), "*").value()).isEqualTo("1");
		assertThat(later.user("risk.perTrade.percent", "*").pending()).isNull();
	}
}
