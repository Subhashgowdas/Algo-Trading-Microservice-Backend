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
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.algotrade.orderservice.mode.TradingMode;

class SettingsServiceTest {

	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	/** 11:30 in India on 17 Dec 2026. */
	private static final Instant NOW = Instant.parse("2026-12-17T06:00:00Z");
	private static final Instant EARLIER = NOW.minusSeconds(60);
	/** Midnight in India at the start of 18 Dec. */
	private static final Instant NEXT_DAY = Instant.parse("2026-12-17T18:30:00Z");
	private static final Set<String> TRADER = Set.of("ROLE_TRADER");

	private final SettingDefinitionRepository definitions = mock(SettingDefinitionRepository.class);
	private final SettingValueRepository values = mock(SettingValueRepository.class);
	private final SettingLockRepository locks = mock(SettingLockRepository.class);
	private final SettingsService service = new SettingsService(definitions, values, locks, Clock.fixed(NOW, IST));
	private final List<SettingValue> rows = new ArrayList<>();
	private final List<SettingLock> lockRows = new ArrayList<>();
	private final SettingDefinition precommit = Defs.precommit();

	@BeforeEach
	void setUp() {
		List<SettingDefinition> all = List.of(Defs.riskPerTrade(), Defs.dailyLossScope(), Defs.dailyLoss(),
				Defs.cooldown(), precommit, Defs.undefinedRisk());
		when(definitions.findAllByOrderByDisplayOrder()).thenReturn(all);
		when(definitions.findAll()).thenReturn(all);
		when(definitions.findById(anyString())).thenReturn(Optional.empty());
		all.forEach(d -> when(definitions.findById(d.getKey())).thenReturn(Optional.of(d)));
		when(values.findForUser(org.mockito.ArgumentMatchers.eq(7L), any())).thenAnswer(call -> {
			Collection<String> roles = call.getArgument(1);
			return rows.stream()
					.filter(r -> Long.valueOf(7).equals(r.getUserId()) || roles.contains(r.getRoleCode()))
					.toList();
		});
		when(values.findByRoleCodeOrderById(anyString())).thenAnswer(call -> rows.stream()
				.filter(r -> call.getArgument(0).equals(r.getRoleCode())).toList());
		when(values.save(any(SettingValue.class))).thenAnswer(call -> {
			SettingValue row = call.getArgument(0);
			org.springframework.test.util.ReflectionTestUtils.setField(row, "id", (long) rows.size() + 1);
			rows.add(row);
			return call.getArgument(0);
		});
		when(locks.findForUser(org.mockito.ArgumentMatchers.eq(7L), any())).thenAnswer(call -> {
			Collection<String> roles = call.getArgument(1);
			return lockRows.stream()
					.filter(l -> Long.valueOf(7).equals(l.getUserId()) || roles.contains(l.getRoleCode())).toList();
		});
		when(locks.findByUserIdOrderById(org.mockito.ArgumentMatchers.anyLong())).thenAnswer(call -> lockRows.stream()
				.filter(l -> Long.valueOf((long) call.getArgument(0)).equals(l.getUserId())).toList());
		when(locks.findByRoleCodeOrderById(anyString())).thenAnswer(call -> lockRows.stream()
				.filter(l -> call.getArgument(0).equals(l.getRoleCode())).toList());
		when(values.findByUserIdOrderByIdDesc(org.mockito.ArgumentMatchers.anyLong(), any())).thenAnswer(call -> rows
				.reversed().stream().filter(r -> Long.valueOf((long) call.getArgument(0)).equals(r.getUserId())).toList());
		when(locks.findByUserIdOrderByIdDesc(org.mockito.ArgumentMatchers.anyLong(), any())).thenAnswer(call -> lockRows
				.reversed().stream().filter(l -> Long.valueOf((long) call.getArgument(0)).equals(l.getUserId())).toList());
		when(locks.save(any(SettingLock.class))).thenAnswer(call -> {
			lockRows.add(call.getArgument(0));
			return call.getArgument(0);
		});
	}

	private String live(String key) {
		return service.resolvedForTrader(7, TRADER, TradingMode.LIVE, "ZERODHA").get(key);
	}

	private String paper(String key) {
		return service.resolvedForTrader(7, TRADER, TradingMode.PAPER, "PAPER").get(key);
	}

	// ---------------------------------------------------------------- paper and live rules apart

	@Test
	void theRolesDefaultIsTheDefaultOnBothSides() {
		roleHas("risk.perTrade.percent", "2");

		assertThat(live("risk.perTrade.percent")).isEqualTo("2");
		assertThat(paper("risk.perTrade.percent")).isEqualTo("2");
	}

	@Test
	void aPaperChangeNeverTouchesLiveNorTheReverse() {
		roleHas("risk.perTrade.percent", "2");

		var view = service.setOwn(7, TRADER, TradingMode.PAPER, "risk.perTrade.percent", null, "4", null);
		assertThat(view.mode()).isEqualTo(TradingMode.PAPER);
		assertThat(saved().getMode()).isEqualTo(TradingMode.PAPER);
		assertThat(paper("risk.perTrade.percent")).isEqualTo("4");
		assertThat(live("risk.perTrade.percent")).isEqualTo("2");

		service.setOwn(7, TRADER, TradingMode.LIVE, "risk.perTrade.percent", null, "1", null);
		assertThat(live("risk.perTrade.percent")).isEqualTo("1");
		assertThat(paper("risk.perTrade.percent")).isEqualTo("4");
		assertThat(service.ownHistory(7, TradingMode.PAPER, null)).extracting(SettingsDtos.HistoryEntry::value)
				.containsExactly("4");
	}

	@Test
	void onPaperEveryChangeAppliesAtOnceEvenWithPrecommitment() {
		roleHas("risk.perTrade.percent", "2");
		roleHas(SettingsService.PRECOMMIT, "true");

		service.setOwn(7, TRADER, TradingMode.PAPER, "risk.perTrade.percent", null, "4", null);

		assertThat(saved().getEffectiveFrom()).isEqualTo(NOW);
		assertThat(paper("risk.perTrade.percent")).isEqualTo("4");
	}

	@Test
	void onPaperATraderMaySetWhatTheAdminKeepsOnLive() {
		roleHas("risk.perTrade.percent", "2");
		service.setOverridable(1, "risk.perTrade.percent", false);

		assertCode(() -> service.setOwn(7, TRADER, TradingMode.LIVE, "risk.perTrade.percent", null, "4", null),
				"SETTING_LOCKED");
		service.setOwn(7, TRADER, TradingMode.PAPER, "risk.perTrade.percent", null, "4", null);
		assertThat(paper("risk.perTrade.percent")).isEqualTo("4");
		assertThat(live("risk.perTrade.percent")).isEqualTo("2");
		// pre-commitment is about live trading: not a paper rule
		assertCode(() -> service.setOwn(7, TRADER, TradingMode.PAPER, SettingsService.PRECOMMIT, null, "true", null),
				"SETTING_LOCKED");
	}

	// ---------------------------------------------------------------- the admin's locks (live only)

	@Test
	void aTradersLockPinsTheRolesDefaultAndStopsTheirChanges() {
		roleHas("risk.perTrade.percent", "2");
		rows.add(SettingValue.user(7, TradingMode.LIVE, "risk.perTrade.percent", "*", "4", EARLIER, null, EARLIER));
		assertThat(live("risk.perTrade.percent")).isEqualTo("4");

		var locked = service.lock(1, 7L, null, "risk.perTrade.percent", null, null, "losing with high risk");

		assertThat(locked).extracting(SettingsDtos.LockEntry::key).containsExactly("risk.perTrade.percent");
		assertThat(live("risk.perTrade.percent")).isEqualTo("2");
		var scope = service.forTrader(7, TRADER, TradingMode.LIVE, List.of()).getFirst().scopes().getFirst();
		assertThat(scope.source()).isEqualTo(Source.USER_LOCK);
		assertThat(scope.lock().reason()).isEqualTo("losing with high risk");
		assertCode(() -> service.setOwn(7, TRADER, TradingMode.LIVE, "risk.perTrade.percent", null, "3", null),
				"LOCKED_BY_ADMIN");
		assertCode(() -> service.clearOwn(7, TRADER, TradingMode.LIVE, "risk.perTrade.percent", null, null),
				"LOCKED_BY_ADMIN");

		// paper is the trader's own
		service.setOwn(7, TRADER, TradingMode.PAPER, "risk.perTrade.percent", null, "5", null);
		assertThat(paper("risk.perTrade.percent")).isEqualTo("5");
	}

	@Test
	void aRoleLockWithAValueBindsEveryoneInTheRole() {
		roleHas("risk.perTrade.percent", "2");
		rows.add(SettingValue.user(7, TradingMode.LIVE, "risk.perTrade.percent", "*", "4", EARLIER, null, EARLIER));

		service.lock(1, null, "ROLE_TRADER", "risk.perTrade.percent", null, "1.5", null);

		assertThat(live("risk.perTrade.percent")).isEqualTo("1.5");
		var scope = service.forTrader(7, TRADER, TradingMode.LIVE, List.of()).getFirst().scopes().getFirst();
		assertThat(scope.source()).isEqualTo(Source.ROLE_LOCK);
		assertThat(service.forRole("ROLE_TRADER", List.of()).getFirst().scopes().getFirst().lock().value())
				.isEqualTo("1.5");
	}

	@Test
	void aTradersLockBeatsTheirRolesLock() {
		roleHas("risk.perTrade.percent", "2");
		service.lock(1, null, "ROLE_TRADER", "risk.perTrade.percent", null, "1.5", null);
		service.lock(1, 7L, null, "risk.perTrade.percent", null, "1", null);

		assertThat(live("risk.perTrade.percent")).isEqualTo("1");
	}

	@Test
	void releasingALockBringsBackTheTradersOwnValue() {
		roleHas("risk.perTrade.percent", "2");
		rows.add(SettingValue.user(7, TradingMode.LIVE, "risk.perTrade.percent", "*", "4", EARLIER, null, EARLIER));
		service.lock(1, 7L, null, "risk.perTrade.percent", null, null, null);

		var left = service.unlock(1, 7L, null, "risk.perTrade.percent", null, null);

		assertThat(left).isEmpty();
		assertThat(live("risk.perTrade.percent")).isEqualTo("4");
		assertThat(service.lockHistory(7L, null, null)).extracting(SettingsDtos.LockEntry::locked)
				.containsExactly(false, true);
		// releasing again saves nothing
		service.unlock(1, 7L, null, "risk.perTrade.percent", null, null);
		assertThat(lockRows).hasSize(2);
	}

	@Test
	void aLockIsOnATraderOrARoleNeverBothOrNeither() {
		assertCode(() -> service.lock(1, 7L, "ROLE_TRADER", "risk.perTrade.percent", null, null, null), "ONE_TARGET");
		assertCode(() -> service.lock(1, null, null, "risk.perTrade.percent", null, null, null), "ONE_TARGET");
		assertCode(() -> service.lock(1, null, "trader", "risk.perTrade.percent", null, null, null), "ROLE_INVALID");
	}

	@Test
	void aLockedValueStaysWithinTheGuardRail() {
		assertCode(() -> service.lock(1, 7L, null, "risk.perTrade.percent", null, "0.5", null), "OUTSIDE_GUARD_RAIL");
		assertThat(lockRows).isEmpty();
	}

	@Test
	void preCommitmentCanBeLockedOnForOneTrader() {
		assertThat(service.precommitted(7, TRADER)).isFalse();

		service.lock(1, 7L, null, SettingsService.PRECOMMIT, null, "true", null);

		assertThat(service.precommitted(7, TRADER)).isTrue();
	}

	private void roleHas(String key, String value) {
		rows.add(SettingValue.role("ROLE_TRADER", key, "*", value, EARLIER, 1, null, EARLIER));
	}

	@Test
	void nothingIsSetUntilTheAdminSetsIt() {
		assertThat(service.resolvedForTrader(7, TRADER, TradingMode.PAPER, "PAPER").get("risk.perTrade.percent")).isNull();

		var mine = service.forTrader(7, TRADER, TradingMode.LIVE, List.of()).getFirst().scopes().getFirst();
		assertThat(mine.value()).isNull();
		assertThat(mine.source()).isNull();
	}

	@Test
	void adminValuesApplyAtOnceToEveryoneWithTheRole() {
		service.setForRole(1, "ROLE_TRADER", "risk.perTrade.percent", null, "1.5", null);

		assertThat(saved().getEffectiveFrom()).isEqualTo(NOW);
		assertThat(saved().getRoleCode()).isEqualTo("ROLE_TRADER");
		var mine = service.forTrader(7, TRADER, TradingMode.LIVE, List.of()).getFirst().scopes().getFirst();
		assertThat(mine.value()).isEqualTo("1.5");
		assertThat(mine.source()).isEqualTo(Source.ROLE);
		assertThat(mine.sourceRole()).isEqualTo("ROLE_TRADER");
		assertThat(service.resolvedForTrader(7, Set.of("ROLE_USER"), TradingMode.PAPER, "PAPER").get("risk.perTrade.percent")).isNull();
	}

	@Test
	void theAdminScreenShowsOneRolesValuesOnly() {
		service.setForRole(1, "ROLE_USER", "risk.perTrade.percent", null, "1", null);

		assertThat(service.forRole("ROLE_TRADER", List.of()).getFirst().scopes().getFirst().value()).isNull();
		assertThat(service.forRole("ROLE_USER", List.of()).getFirst().scopes().getFirst().value()).isEqualTo("1");
	}

	@Test
	void aRoleMustLookLikeOne() {
		assertCode(() -> service.forRole("trader", List.of()), "ROLE_INVALID");
		assertCode(() -> service.setForRole(1, null, "risk.perTrade.percent", null, "2", null), "ROLE_INVALID");
	}

	@Test
	void withPrecommitmentNotSetEveryChangeAppliesAtOnce() {
		roleHas("risk.perTrade.percent", "2");

		service.setOwn(7, TRADER, TradingMode.LIVE, "risk.perTrade.percent", null, "4", null);

		assertThat(saved().getEffectiveFrom()).isEqualTo(NOW);
	}

	@Test
	void withPrecommitmentOnALooserChangeWaitsForTheNextDay() {
		roleHas("risk.perTrade.percent", "2");
		roleHas(SettingsService.PRECOMMIT, "true");

		var view = service.setOwn(7, TRADER, TradingMode.LIVE, "risk.perTrade.percent", null, "3", null);

		assertThat(saved().getEffectiveFrom()).isEqualTo(NEXT_DAY);
		var scope = view.scopes().getFirst();
		assertThat(scope.value()).isEqualTo("2"); // the role's value still applies today
		assertThat(scope.pending().value()).isEqualTo("3");
		assertThat(scope.pending().effectiveFrom()).isEqualTo(NEXT_DAY);
	}

	@Test
	void withPrecommitmentOnAStricterChangeAppliesAtOnce() {
		roleHas("risk.perTrade.percent", "2");
		roleHas(SettingsService.PRECOMMIT, "true");

		var view = service.setOwn(7, TRADER, TradingMode.LIVE, "risk.perTrade.percent", null, "1", "smaller size this week");

		assertThat(saved().getEffectiveFrom()).isEqualTo(NOW);
		assertThat(view.scopes().getFirst().value()).isEqualTo("1");
		assertThat(view.scopes().getFirst().pending()).isNull();
	}

	@Test
	void withPrecommitmentOnClearingAStricterOwnValueIsALoosening() {
		roleHas("behaviour.cooldownAfterLoss.minutes", "15");
		roleHas(SettingsService.PRECOMMIT, "true");
		rows.add(SettingValue.user(7, TradingMode.LIVE, "behaviour.cooldownAfterLoss.minutes", "*", "60", EARLIER, null, EARLIER));

		service.clearOwn(7, TRADER, TradingMode.LIVE, "behaviour.cooldownAfterLoss.minutes", null, null);

		assertThat(saved().getValue()).isNull();
		assertThat(saved().getEffectiveFrom()).isEqualTo(NEXT_DAY);
	}

	@Test
	void tradersCannotChangeALockedSetting() {
		assertCode(() -> service.setOwn(7, TRADER, TradingMode.LIVE, SettingsService.PRECOMMIT, null, "false", null), "SETTING_LOCKED");
		verify(values, never()).save(any());
	}

	@Test
	void tradersMayGoBelowTheGuardRailButAdminsMayNot() {
		service.setOwn(7, TRADER, TradingMode.LIVE, "risk.perTrade.percent", null, "0.5", null);
		assertThat(saved().getValue()).isEqualTo("0.5");

		assertCode(() -> service.setForRole(1, "ROLE_TRADER", "risk.perTrade.percent", null, "0.5", null),
				"OUTSIDE_GUARD_RAIL");
	}

	@Test
	void perBrokerDailyLossLimits() {
		roleHas("risk.dailyLoss.percent", "3");
		service.setOwn(7, TRADER, TradingMode.LIVE, "risk.dailyLoss.percent", "ZERODHA", "1", null);

		var dailyLoss = service.forTrader(7, TRADER, TradingMode.LIVE, List.of("ZERODHA", "FYERS")).stream()
				.filter(v -> v.definition().key().equals("risk.dailyLoss.percent")).findFirst().orElseThrow();
		assertThat(dailyLoss.scopes()).extracting(SettingsDtos.ScopeValue::scope).containsExactly("*", "ZERODHA", "FYERS");
		assertThat(dailyLoss.scopes()).extracting(SettingsDtos.ScopeValue::value).containsExactly("3", "1", "3");
		assertThat(dailyLoss.scopes().get(1).inherited()).isEqualTo("3");
		assertThat(dailyLoss.scopes().get(1).inheritedRole()).isEqualTo("ROLE_TRADER");
	}

	@Test
	void aGlobalSettingCannotBeSetPerBroker() {
		assertCode(() -> service.setOwn(7, TRADER, TradingMode.LIVE, "risk.perTrade.percent", "ZERODHA", "1", null), "SCOPE_NOT_ALLOWED");
	}

	@Test
	void clearingNothingSavesNothing() {
		service.clearOwn(7, TRADER, TradingMode.LIVE, "risk.perTrade.percent", null, null);
		service.clearForRole(1, "ROLE_TRADER", "risk.perTrade.percent", null, null);

		verify(values, never()).save(any());
	}

	@Test
	void unknownSettingIs404() {
		assertCode(() -> service.setOwn(7, TRADER, TradingMode.LIVE, "risk.nothing", null, "1", null), "SETTING_NOT_FOUND");
	}

	@Test
	void precommitmentCanNeverBeHandedToTraders() {
		assertCode(() -> service.setOverridable(1, SettingsService.PRECOMMIT, true), "PRECOMMIT_ADMIN_ONLY");
		assertThat(precommit.isTraderOverridable()).isFalse();
	}

	@Test
	void labelsComeInDisplayOrder() {
		assertThat(service.labels(List.of("risk.dailyLoss.percent", "risk.perTrade.percent")))
				.containsExactly("risk.perTrade.percent", "risk.dailyLoss.percent");
	}

	private SettingValue saved() {
		ArgumentCaptor<SettingValue> captor = ArgumentCaptor.forClass(SettingValue.class);
		verify(values, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
		return captor.getValue();
	}
}
