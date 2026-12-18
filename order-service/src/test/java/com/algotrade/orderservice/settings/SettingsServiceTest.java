package com.algotrade.orderservice.settings;

import static com.algotrade.orderservice.settings.SettingRulesTest.assertCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SettingsServiceTest {

	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	/** 11:30 in India on 17 Dec 2026. */
	private static final Instant NOW = Instant.parse("2026-12-17T06:00:00Z");
	/** Midnight in India at the start of 18 Dec. */
	private static final Instant NEXT_DAY = Instant.parse("2026-12-17T18:30:00Z");

	private final SettingDefinitionRepository definitions = mock(SettingDefinitionRepository.class);
	private final SettingValueRepository values = mock(SettingValueRepository.class);
	private final SettingsService service = new SettingsService(definitions, values, Clock.fixed(NOW, IST));
	private final List<SettingValue> rows = new ArrayList<>();
	private final SettingDefinition precommit = Defs.precommit();

	@BeforeEach
	void setUp() {
		List<SettingDefinition> all = List.of(Defs.riskPerTrade(), Defs.dailyLossScope(), Defs.dailyLoss(),
				Defs.cooldown(), precommit, Defs.undefinedRisk());
		when(definitions.findAllByOrderByDisplayOrder()).thenReturn(all);
		when(definitions.findById(anyString())).thenReturn(Optional.empty());
		all.forEach(d -> when(definitions.findById(d.getKey())).thenReturn(Optional.of(d)));
		when(values.findPlatformAndUser(7L)).thenAnswer(call -> List.copyOf(rows));
		when(values.findPlatform()).thenAnswer(call -> rows.stream().filter(r -> r.getUserId() == null).toList());
		when(values.save(any(SettingValue.class))).thenAnswer(call -> {
			rows.add(call.getArgument(0));
			return call.getArgument(0);
		});
	}

	@Test
	void aStricterChangeAppliesAtOnce() {
		var view = service.setOwn(7, "risk.perTrade.percent", null, "1", "smaller size this week");

		assertThat(saved().getEffectiveFrom()).isEqualTo(NOW);
		assertThat(view.scopes().getFirst().value()).isEqualTo("1");
		assertThat(view.scopes().getFirst().source()).isEqualTo(Source.USER);
		assertThat(view.scopes().getFirst().pending()).isNull();
	}

	@Test
	void aLooserChangeWaitsForTheNextDay() {
		var view = service.setOwn(7, "risk.perTrade.percent", null, "3", null);

		assertThat(saved().getEffectiveFrom()).isEqualTo(NEXT_DAY);
		var scope = view.scopes().getFirst();
		assertThat(scope.value()).isEqualTo("2"); // still the default today
		assertThat(scope.pending().value()).isEqualTo("3");
		assertThat(scope.pending().effectiveFrom()).isEqualTo(NEXT_DAY);
	}

	@Test
	void clearingAStricterOwnValueIsALoosening() {
		rows.add(SettingValue.user(7, "behaviour.cooldownAfterLoss.minutes", "*", "60", NOW.minusSeconds(60), null,
				NOW.minusSeconds(60)));

		service.clearOwn(7, "behaviour.cooldownAfterLoss.minutes", null, null);

		assertThat(saved().getValue()).isNull();
		assertThat(saved().getEffectiveFrom()).isEqualTo(NEXT_DAY);
	}

	@Test
	void withPrecommitmentOffEveryChangeAppliesAtOnce() {
		rows.add(SettingValue.platform(SettingsService.PRECOMMIT, "*", "false", NOW.minusSeconds(60), 1, null,
				NOW.minusSeconds(60)));

		service.setOwn(7, "risk.perTrade.percent", null, "4", null);

		assertThat(saved().getEffectiveFrom()).isEqualTo(NOW);
	}

	@Test
	void tradersCannotChangeALockedSetting() {
		assertCode(() -> service.setOwn(7, SettingsService.PRECOMMIT, null, "false", null), "SETTING_LOCKED");
		verify(values, never()).save(any());
	}

	@Test
	void tradersMayGoBelowTheGuardRailButAdminsMayNot() {
		service.setOwn(7, "risk.perTrade.percent", null, "0.5", null);
		assertThat(saved().getValue()).isEqualTo("0.5");

		assertCode(() -> service.setPlatform(1, "risk.perTrade.percent", null, "0.5", null), "OUTSIDE_GUARD_RAIL");
	}

	@Test
	void adminDefaultsApplyAtOnceAndReachTraders() {
		service.setPlatform(1, "risk.perTrade.percent", null, "1.5", null);

		assertThat(saved().getEffectiveFrom()).isEqualTo(NOW);
		var mine = service.forTrader(7, List.of()).getFirst().scopes().getFirst();
		assertThat(mine.value()).isEqualTo("1.5");
		assertThat(mine.source()).isEqualTo(Source.PLATFORM);
	}

	@Test
	void perBrokerDailyLossLimits() {
		service.setOwn(7, "risk.dailyLoss.percent", "ZERODHA", "1", null);

		var dailyLoss = service.forTrader(7, List.of("ZERODHA", "FYERS")).stream()
				.filter(v -> v.definition().key().equals("risk.dailyLoss.percent")).findFirst().orElseThrow();
		assertThat(dailyLoss.scopes()).extracting(SettingsDtos.ScopeValue::scope).containsExactly("*", "ZERODHA", "FYERS");
		assertThat(dailyLoss.scopes()).extracting(SettingsDtos.ScopeValue::value).containsExactly("3", "1", "3");
		assertThat(dailyLoss.scopes().get(1).inherited()).isEqualTo("3");
	}

	@Test
	void aGlobalSettingCannotBeSetPerBroker() {
		assertCode(() -> service.setOwn(7, "risk.perTrade.percent", "ZERODHA", "1", null), "SCOPE_NOT_ALLOWED");
	}

	@Test
	void clearingNothingSavesNothing() {
		service.clearOwn(7, "risk.perTrade.percent", null, null);

		verify(values, never()).save(any());
	}

	@Test
	void unknownSettingIs404() {
		assertCode(() -> service.setOwn(7, "risk.nothing", null, "1", null), "SETTING_NOT_FOUND");
	}

	@Test
	void precommitmentCanNeverBeHandedToTraders() {
		assertCode(() -> service.setOverridable(1, SettingsService.PRECOMMIT, true), "PRECOMMIT_ADMIN_ONLY");
		assertThat(precommit.isTraderOverridable()).isFalse();
	}

	private SettingValue saved() {
		ArgumentCaptor<SettingValue> captor = ArgumentCaptor.forClass(SettingValue.class);
		verify(values, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
		return captor.getValue();
	}
}
