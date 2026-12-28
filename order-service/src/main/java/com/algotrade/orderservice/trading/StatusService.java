package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.discipline.AccountState;
import com.algotrade.orderservice.discipline.DisciplineEngine;
import com.algotrade.orderservice.discipline.TradingRules;
import com.algotrade.orderservice.killswitch.KillSwitch;
import com.algotrade.orderservice.killswitch.KillSwitchService;
import com.algotrade.orderservice.killswitch.KillSwitchView;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.settings.SettingsService;
import com.algotrade.orderservice.trading.PlanInputs.Live;
import com.algotrade.orderservice.trading.TradingDtos.AccountView;
import com.algotrade.orderservice.trading.TradingDtos.StatusView;

/**
 * The discipline status of an account, and the kill switches that stop new entries: a user's own
 * (ALL, PAPER or a live broker) and the platform's (admin).
 */
@Service
public class StatusService {

	private final BrokerSides sides;
	private final PlanInputs inputs;
	private final PaperAccounts accounts;
	private final KillSwitchService killSwitches;
	private final SettingsService settings;
	private final OrderManager manager;
	private final Clock clock;
	private final TransactionTemplate write;

	StatusService(BrokerSides sides, PlanInputs inputs, PaperAccounts accounts, KillSwitchService killSwitches,
			SettingsService settings, OrderManager manager, Clock clock, PlatformTransactionManager transactionManager) {
		this.sides = sides;
		this.inputs = inputs;
		this.accounts = accounts;
		this.killSwitches = killSwitches;
		this.settings = settings;
		this.manager = manager;
		this.clock = clock;
		this.write = new TransactionTemplate(transactionManager);
	}

	/**
	 * The discipline status at one broker of the bound side and its account: the paper account, or a
	 * live broker's funds (no starting capital there). No broker named: the side's own.
	 */
	public StatusView status(long userId, Set<String> roles, String brokerCode) {
		String broker = sides.brokerFor(brokerCode);
		TradingRules rules = inputs.rules(userId, roles, broker);
		Live data = inputs.live(userId, broker, null);
		return write.execute(tx -> {
			PaperAccount account = data == null ? accounts.locked(userId) : null;
			BigDecimal cash = data == null ? account.getCash() : data.funds();
			AccountState state = inputs.state(userId, cash, broker, rules, PlanInstrument.NONE);
			AccountView view = data == null
					? new AccountView(account.getStartingCapital(), account.getCash(), state.capital())
					: new AccountView(null, state.cash(), state.capital());
			return new StatusView(DisciplineEngine.status(rules, state, clock.instant()), view,
					killSwitches.view(userId, broker));
		});
	}

	// ---------------------------------------------------------------- kill switch

	/*
	 * A user's switches: ALL stops everything (paper and every live broker), PAPER the paper account,
	 * a live broker's code (ZERODHA) that account. They work across both sides, so these run with no
	 * side bound and enter each side the switch covers.
	 */

	/**
	 * Stops new entries on {@code scope} (null: ALL) for this user now, and cancels the entries still
	 * waiting there.
	 */
	public KillSwitchView engageKillSwitch(long userId, String scope, String reason) {
		String target = scope(scope);
		killSwitches.engage(userId, target, reason, userId);
		String why = reason == null || reason.isBlank() ? "kill switch" : reason.trim();
		String broker = KillSwitch.ALL.equals(target) ? null : target;
		for (TradingMode mode : sidesOf(target)) {
			ModeContext.run(mode, () -> manager.cancelWaitingEntries(userId, broker, why));
		}
		return killSwitches.view(userId, target);
	}

	@Transactional(readOnly = true)
	public KillSwitchView killSwitch(long userId, String scope) {
		return killSwitches.view(userId, scope(scope));
	}

	/**
	 * Off at once for PAPER. A live account's switch, and ALL (which covers live), wait until the next
	 * day when pre-commitment holds the user on live (an admin's setting for their role, or a lock);
	 * else off at once.
	 */
	public KillSwitchView releaseKillSwitch(long userId, Set<String> roles, String scope) {
		String target = scope(scope);
		boolean held = !BrokerSides.PAPER.equals(target) && settings.precommitted(userId, roles);
		killSwitches.release(userId, target, userId, !held);
		return killSwitches.view(userId, target);
	}

	/**
	 * The platform switch (admin): new entries stop for everyone, paper and live; waiting entries are
	 * cancelled on both sides.
	 */
	public KillSwitchView engagePlatformKillSwitch(long adminId, String reason) {
		killSwitches.engage(KillSwitch.PLATFORM, KillSwitch.ALL, reason, adminId);
		String why = "platform kill switch" + (reason == null || reason.isBlank() ? "" : " (" + reason.trim() + ")");
		for (TradingMode mode : TradingMode.values()) {
			ModeContext.run(mode, () -> {
				for (Long userId : manager.traders()) {
					manager.cancelWaitingEntries(userId, null, why);
				}
			});
		}
		return platformView();
	}

	public KillSwitchView releasePlatformKillSwitch(long adminId) {
		killSwitches.release(KillSwitch.PLATFORM, KillSwitch.ALL, adminId, true);
		return platformView();
	}

	@Transactional(readOnly = true)
	public KillSwitchView platformView() {
		KillSwitchView v = killSwitches.view(KillSwitch.PLATFORM, KillSwitch.ALL);
		return new KillSwitchView(KillSwitch.ALL, v.on(), v.reason(), v.engagedAt(), v.releaseAt(), v.platformOn(),
				v.platformReason(), false, List.of());
	}

	/** ALL (none named), PAPER, or a live broker switched on here; else 400 UNKNOWN_SCOPE. */
	private String scope(String asked) {
		String scope = asked == null || asked.isBlank() ? KillSwitch.ALL : asked.trim().toUpperCase(Locale.ROOT);
		if (!KillSwitch.ALL.equals(scope) && sides.find(scope).isEmpty()) {
			throw new TradingException(TradingError.UNKNOWN_SCOPE, "A kill switch is for ALL, PAPER or a live broker switched"
					+ " on here (" + String.join(", ", sides.live()) + ").");
		}
		return scope;
	}

	private static List<TradingMode> sidesOf(String scope) {
		return KillSwitch.ALL.equals(scope) ? List.of(TradingMode.values()) : List.of(TradingMode.of(scope));
	}
}
