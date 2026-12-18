package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.BrokerData;
import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.discipline.AccountState;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.DisciplineEngine;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.discipline.TradingRules;
import com.algotrade.orderservice.killswitch.KillSwitch;
import com.algotrade.orderservice.killswitch.KillSwitchService;
import com.algotrade.orderservice.killswitch.KillSwitchView;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.paper.PaperExchange;
import com.algotrade.orderservice.paper.PaperPriceBook;
import com.algotrade.orderservice.settings.SettingsService;
import com.algotrade.orderservice.trading.TradingDtos.AccountView;
import com.algotrade.orderservice.trading.TradingDtos.EventView;
import com.algotrade.orderservice.trading.TradingDtos.PlanList;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;
import com.algotrade.orderservice.trading.TradingDtos.PriceItem;
import com.algotrade.orderservice.trading.TradingDtos.StatusView;

/**
 * Trade plans for the API: the discipline engine's decisions, the views, the kill switch and the
 * paper account. Orders themselves belong to the {@link OrderManager}; methods that reach it carry
 * no transaction at all, because an order must be committed before the broker is called. They read
 * through {@link #read}, a short transaction of its own: a read made in one scope with the manager's
 * work would be served from that scope's persistence context, as it was before the work ran.
 * <p>
 * A plan for a live broker (ZERODHA) is judged on that broker's data: its last price and the funds
 * free there ({@link BrokerData}). They are read before the user's lock is taken, so no broker call
 * runs inside a database transaction; without them nothing is decided (no login: 409, broker not
 * answering: 503).
 */
@Service
public class TradingService {

	public static final String PAPER = PaperExchange.CODE;
	private static final String PRECOMMIT = "discipline.precommit.enabled";
	private static final EnumSet<PlanStatus> ACTIVE = EnumSet.of(PlanStatus.PENDING_ENTRY, PlanStatus.OPEN);

	private final SettingsService settings;
	private final AccountStateService states;
	private final PaperAccounts accounts;
	private final PaperPriceBook prices;
	private final PaperExchange paper;
	private final OrderManager manager;
	private final KillSwitchService killSwitches;
	private final TradePlanRepository plans;
	private final BrokerOrderRepository orders;
	private final OrderEventRepository events;
	private final Clock clock;
	private final TransactionTemplate read;
	private final TransactionTemplate write;
	private final Map<String, BrokerData> live;

	public TradingService(SettingsService settings, AccountStateService states, PaperAccounts accounts,
			PaperPriceBook prices, PaperExchange paper, OrderManager manager, KillSwitchService killSwitches,
			TradePlanRepository plans, BrokerOrderRepository orders, OrderEventRepository events, Clock clock,
			PlatformTransactionManager transactionManager, List<BrokerData> brokerData) {
		this.settings = settings;
		this.states = states;
		this.accounts = accounts;
		this.prices = prices;
		this.paper = paper;
		this.manager = manager;
		this.killSwitches = killSwitches;
		this.plans = plans;
		this.orders = orders;
		this.events = events;
		this.clock = clock;
		this.read = new TransactionTemplate(transactionManager);
		this.read.setReadOnly(true);
		this.write = new TransactionTemplate(transactionManager);
		this.live = brokerData.stream().collect(Collectors.toUnmodifiableMap(BrokerData::code, d -> d));
	}

	/** Where plans can go here: PAPER first, then each live broker that is switched on. */
	public List<String> brokers() {
		return Stream.concat(Stream.of(PAPER), live.keySet().stream().sorted())
				.toList();
	}

	// ---------------------------------------------------------------- plans

	/** What the engine would decide, without placing anything (the ticket's live preview). */
	public Decision check(long userId, PlanRequest request) {
		Live data = liveData(userId, request.brokerCode(), request.instrument());
		return write.execute(status -> decide(userId, accounts.locked(userId), request, data));
	}

	/**
	 * Decides the plan; an approved plan sets its money aside and sends its entry. The same
	 * {@code clientKey} again returns the first plan, placing nothing.
	 */
	public PlanView submit(long userId, PlanRequest request, String clientKey) {
		Live data = liveData(userId, request.brokerCode(), request.instrument());
		long planId = manager.submit(userId, request, clientKey, account -> decide(userId, account, request, data));
		return freshView(userId, planId);
	}

	/** Closes an open position at market. Always allowed: limits and the kill switch stop entries, never exits. */
	public PlanView exit(long userId, long planId) {
		TradePlan plan = read.execute(status -> plan0(userId, planId));
		if (PAPER.equals(plan.getBrokerCode()) && prices.quote(plan.getInstrument()).isEmpty()) {
			throw TradingException.conflict("NO_PRICE", "No price for " + plan.getInstrument() + ": set one before exiting.");
		}
		manager.exit(userId, planId);
		return freshView(userId, planId);
	}

	public PlanView cancel(long userId, long planId) {
		manager.cancel(userId, planId);
		return freshView(userId, planId);
	}

	@Transactional(readOnly = true)
	public PlanView plan(long userId, long planId) {
		return view(plan0(userId, planId));
	}

	@Transactional(readOnly = true)
	public List<PlanView> plans(long userId, PlanList which) {
		List<TradePlan> found = switch (which) {
			case OPEN -> plans.findByUserIdAndStatusInOrderByIdDesc(userId, ACTIVE);
			case RECENT -> plans.findByUserIdOrderByIdDesc(userId, Limit.of(50));
			case TODAY -> {
				Instant dayStart = LocalDate.ofInstant(clock.instant(), clock.getZone()).atStartOfDay(clock.getZone())
						.toInstant();
				yield plans.findByUserIdOrderByIdDesc(userId, Limit.of(200)).stream()
						.filter(p -> p.getStatus().isActive() || !p.getCreatedAt().isBefore(dayStart)
								|| (p.getClosedAt() != null && !p.getClosedAt().isBefore(dayStart)))
						.toList();
			}
		};
		Map<Long, List<BrokerOrder>> byPlan = found.isEmpty() ? Map.of()
				: orders.findByPlanIdInOrderById(found.stream().map(TradePlan::getId).toList()).stream()
						.collect(Collectors.groupingBy(BrokerOrder::getPlanId));
		return found.stream().map(p -> PlanView.of(p, byPlan.getOrDefault(p.getId(), List.of()))).toList();
	}

	@Transactional(readOnly = true)
	public List<EventView> events(long userId, long planId) {
		plan0(userId, planId);
		return events.findByPlanIdAndUserIdOrderById(planId, userId).stream().map(EventView::of).toList();
	}

	/** Rebuilds the plan from its journal alone and compares with the tables. */
	@Transactional(readOnly = true)
	public TradingDtos.JournalCheck journalCheck(long userId, long planId) {
		TradePlan plan = plan0(userId, planId);
		JournalReplay.Replayed replayed = JournalReplay.replay(events.findByPlanIdAndUserIdOrderById(planId, userId));
		List<String> differences = JournalReplay.differences(replayed, plan, orders.findByPlanIdOrderById(planId));
		return new TradingDtos.JournalCheck(differences.isEmpty(), replayed.planStatus(), differences);
	}

	/** The discipline status at the paper broker, the kill switch, and the paper account. */
	public StatusView status(long userId) {
		return status(userId, PAPER);
	}

	/**
	 * The discipline status at one broker and its account: the paper account, or a live broker's
	 * funds (no starting capital there).
	 */
	public StatusView status(long userId, String brokerCode) {
		String broker = brokerCode == null || brokerCode.isBlank() ? PAPER : brokerCode.trim().toUpperCase(Locale.ROOT);
		Live data = liveData(userId, broker, null);
		return write.execute(tx -> {
			PaperAccount account = accounts.locked(userId);
			TradingRules rules = rulesFor(userId, broker);
			BigDecimal cash = data == null ? account.getCash() : data.funds();
			AccountState state = states.stateOf(userId, cash, broker, rules.dailyLossPerBroker() ? broker : null, null)
					.withKillSwitch(killSwitches.activeReason(userId));
			AccountView view = data == null ? accountView(account, state)
					: new AccountView(null, state.cash(), state.capital());
			return new StatusView(DisciplineEngine.status(rules, state, clock.instant()), view, killSwitches.view(userId));
		});
	}

	// ---------------------------------------------------------------- kill switch

	/** Stops new entries for this user now, and cancels the entries still waiting. */
	public KillSwitchView engageKillSwitch(long userId, String reason) {
		killSwitches.engage(userId, reason, userId);
		manager.cancelWaitingEntries(userId, reason == null || reason.isBlank() ? "kill switch" : reason.trim());
		return killSwitches.view(userId);
	}

	/** Off at once when pre-commitment is off; otherwise from the next day. */
	public KillSwitchView releaseKillSwitch(long userId) {
		boolean precommit = "true".equalsIgnoreCase(settings.resolvedForTrader(userId, PAPER).get(PRECOMMIT));
		killSwitches.release(userId, userId, !precommit);
		return killSwitches.view(userId);
	}

	/** The platform switch (admin): new entries stop for everyone; waiting entries are cancelled. */
	public KillSwitchView engagePlatformKillSwitch(long adminId, String reason) {
		killSwitches.engage(KillSwitch.PLATFORM, reason, adminId);
		String why = "platform kill switch" + (reason == null || reason.isBlank() ? "" : " (" + reason.trim() + ")");
		for (Long userId : manager.usersWithWaitingEntries()) {
			manager.cancelWaitingEntries(userId, why);
		}
		return platformView();
	}

	public KillSwitchView releasePlatformKillSwitch(long adminId) {
		killSwitches.release(KillSwitch.PLATFORM, adminId, true);
		return platformView();
	}

	@Transactional(readOnly = true)
	public KillSwitchView platformView() {
		KillSwitchView v = killSwitches.view(KillSwitch.PLATFORM);
		return new KillSwitchView(v.platformOn(), v.platformReason(), v.engagedAt(), v.releaseAt(), v.platformOn(),
				v.platformReason());
	}

	// ---------------------------------------------------------------- paper account and prices

	@Transactional
	public AccountView resetAccount(long userId, BigDecimal startingCapital) {
		PaperAccount account = accounts.locked(userId);
		if (!plans.findByUserIdAndStatusInOrderByIdDesc(userId, ACTIVE).isEmpty()) {
			throw TradingException.conflict("POSITIONS_OPEN", "Close or cancel every open plan before resetting the account.");
		}
		account.reset(startingCapital, clock.instant());
		return new AccountView(account.getStartingCapital(), account.getCash(), account.getCash());
	}

	public List<Quote> prices() {
		return prices.all();
	}

	/** Sets prices; the paper broker fills the orders they reach, and reports each fill. */
	public List<Quote> updatePrices(List<PriceItem> items) {
		List<Quote> updated = items.stream()
				.map(item -> prices.update(Instruments.normalize(item.instrument()), item.price()))
				.toList();
		for (Quote quote : updated) {
			paper.onPrice(quote.instrument(), quote.lastPrice());
		}
		return updated;
	}

	// ---------------------------------------------------------------- helpers

	/** {@code data} null: the paper broker, judged on its price book and the paper account. */
	private Decision decide(long userId, PaperAccount account, PlanRequest request, Live data) {
		TradingRules rules = rulesFor(userId, request.brokerCode());
		BigDecimal cash = data == null ? account.getCash() : data.funds();
		Quote quote = data == null ? prices.quote(request.instrument()).orElse(null) : data.quote();
		AccountState state = states.stateOf(userId, cash, request.brokerCode(),
				rules.dailyLossPerBroker() ? request.brokerCode() : null, request.instrument())
				.withKillSwitch(killSwitches.activeReason(userId));
		return DisciplineEngine.decide(request, rules, state, quote, clock.instant());
	}

	/** A live broker's price (null: it has none) and free funds, read outside any transaction. */
	private record Live(Quote quote, BigDecimal funds) {}

	/**
	 * Null for the paper broker. For a live one: its data now, or a refusal that says why.
	 *
	 * @param instrument null: no price needed (the status screen)
	 */
	private Live liveData(long userId, String brokerCode, String instrument) {
		if (PAPER.equals(brokerCode)) {
			return null;
		}
		BrokerData data = live.get(brokerCode);
		if (data == null) {
			throw TradingException.invalid("BROKER_NOT_AVAILABLE", brokerCode + " is not switched on here.");
		}
		try {
			Quote quote = instrument == null ? null : data.quote(userId, instrument).orElse(null);
			return new Live(quote, data.availableFunds(userId, instrument));
		} catch (BrokerDataException e) {
			if (e.reason() == BrokerDataException.Reason.NOT_LOGGED_IN) {
				throw TradingException.conflict("BROKER_LOGIN_REQUIRED", e.getMessage());
			}
			throw TradingException.unavailable("BROKER_DATA_UNAVAILABLE", e.getMessage());
		}
	}

	private TradingRules rulesFor(long userId, String brokerCode) {
		return TradingRules.from(settings.resolvedForTrader(userId, brokerCode)::get);
	}

	/** The plan as the database has it now, after the manager's work. */
	private PlanView freshView(long userId, long planId) {
		return read.execute(status -> view(plan0(userId, planId)));
	}

	private TradePlan plan0(long userId, long planId) {
		return plans.findByIdAndUserId(planId, userId)
				.orElseThrow(() -> TradingException.notFound("PLAN_NOT_FOUND", "No plan " + planId));
	}

	private PlanView view(TradePlan plan) {
		return PlanView.of(plan, orders.findByPlanIdOrderById(plan.getId()));
	}

	private static AccountView accountView(PaperAccount account, AccountState state) {
		return new AccountView(account.getStartingCapital(), account.getCash(), state.capital());
	}

}
