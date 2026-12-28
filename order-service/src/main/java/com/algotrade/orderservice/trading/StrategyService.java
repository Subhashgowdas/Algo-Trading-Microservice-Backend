package com.algotrade.orderservice.trading;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.discipline.AccountState;
import com.algotrade.orderservice.discipline.DisciplineEngine;
import com.algotrade.orderservice.discipline.Intraday;
import com.algotrade.orderservice.discipline.StrategyDecision;
import com.algotrade.orderservice.discipline.TradingRules;
import com.algotrade.orderservice.killswitch.KillSwitchService;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.trading.StrategyDtos.ExitsBody;
import com.algotrade.orderservice.trading.StrategyDtos.LegPrice;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyBody;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyCheck;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyList;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyPlaced;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyView;

/**
 * Option strategies from the API: checked as one trade by the discipline engine, placed, changed and closed whole.
 * As in {@link PlanService}, nothing here carries a transaction over the {@link OrderManager}'s work, and the broker is
 * read before the user's lock is taken.
 */
@Service
public class StrategyService {

	private static final Limit RECENT = Limit.of(50);

	private final BrokerSides sides;
	private final PlanInputs inputs;
	private final StrategyInputs strategyInputs;
	private final PlanViews views;
	private final OptionStrategyRepository strategies;
	private final TradePlanRepository plans;
	private final PaperAccounts accounts;
	private final OrderManager manager;
	private final IntradayHours intraday;
	private final MarketHours market;
	private final KillSwitchService killSwitches;
	private final Clock clock;
	private final TransactionTemplate write;

	StrategyService(BrokerSides sides, PlanInputs inputs, StrategyInputs strategyInputs, PlanViews views,
			OptionStrategyRepository strategies, TradePlanRepository plans, PaperAccounts accounts, OrderManager manager,
			IntradayHours intraday, MarketHours market, KillSwitchService killSwitches, Clock clock, PlatformTransactionManager transactions) {
		this.sides = sides;
		this.inputs = inputs;
		this.strategyInputs = strategyInputs;
		this.views = views;
		this.strategies = strategies;
		this.plans = plans;
		this.accounts = accounts;
		this.manager = manager;
		this.intraday = intraday;
		this.market = market;
		this.killSwitches = killSwitches;
		this.clock = clock;
		this.write = new TransactionTemplate(transactions);
	}

	/** What the engine would decide now, without placing anything. */
	public StrategyCheck check(long userId, Set<String> roles, StrategyBody body) {
		String broker = sides.brokerFor(body.brokerCode());
		TradingRules rules = inputs.rules(userId, roles, broker);
		StrategyInputs.Read read = strategyInputs.read(userId, body, broker, rules, clock.instant());
		StrategyDecision decision = write.execute(status -> decide(userId, broker, rules, read,
				read.funds() == null ? accounts.locked(userId) : null));
		return new StrategyCheck(decision, read.request().legs().stream().map(leg -> new LegPrice(leg.instrument(),
				leg.quote() == null ? null : leg.quote().lastPrice(), leg.price())).toList());
	}

	/** Decides the strategy; an approved one sets its margin aside and sends its legs. The same client key again places nothing. */
	public StrategyPlaced place(long userId, Set<String> roles, StrategyBody body) {
		if (body.clientKey() == null) {
			throw new TradingException(TradingError.INVALID_CHOICES, "Placing a strategy needs its clientKey.");
		}
		String broker = sides.brokerFor(body.brokerCode());
		OptionStrategy seen = views.reading(() -> strategies.findByUserIdAndClientKey(userId, body.clientKey()).orElse(null));
		if (seen != null) {
			return new StrategyPlaced(get(userId, seen.getId()), null);
		}
		String stopped = killSwitches.activeReason(userId, broker);
		if (stopped != null) {
			throw new TradingException(TradingError.KILL_SWITCH, "Kill switch is on: " + stopped);
		}
		TradingRules rules = inputs.rules(userId, roles, broker);
		StrategyInputs.Read read = strategyInputs.read(userId, body, broker, rules, clock.instant());
		StrategyLifecycle.Placed placed = manager.placeStrategy(userId, read.draft(), body.clientKey(),
				account -> decide(userId, broker, rules, read, account));
		return new StrategyPlaced(placed.strategyId() == null ? null : get(userId, placed.strategyId()), placed.decision());
	}

	/** @param account the paper account; null for a live broker */
	private StrategyDecision decide(long userId, String broker, TradingRules rules, StrategyInputs.Read read,
			PaperAccount account) {
		Instant now = clock.instant();
		AccountState state = inputs.state(userId, account == null ? read.funds() : account.getCash(), broker, rules, read.on());
		Intraday hours = read.request().product() == Product.MIS
				? intraday.on(broker, read.on().name(), now).orElse(null) : null;
		return DisciplineEngine.decide(read.request(), rules, state, read.margin(), hours,
				market.session(read.on().name(), account != null, now).orElse(null), now);
	}

	public StrategyView get(long userId, long strategyId) {
		return views.reading(() -> view(List.of(strategies.findByIdAndUserId(strategyId, userId).orElseThrow(
				() -> new TradingException(TradingError.STRATEGY_NOT_FOUND, "No strategy " + strategyId)))).getFirst());
	}

	public List<StrategyView> list(long userId, StrategyList which) {
		return views.reading(() -> view(switch (which) {
			case OPEN -> strategies.findByUserIdAndStatusInOrderByIdDesc(userId,
					EnumSet.of(StrategyStatus.PLACING, StrategyStatus.OPEN, StrategyStatus.CLOSING));
			case RECENT -> strategies.findByUserIdOrderByIdDesc(userId, RECENT);
		}));
	}

	/** A new stop-loss and target: they may lower what it risks, never raise it. */
	public StrategyView change(long userId, long strategyId, ExitsBody body) {
		manager.changeStrategy(userId, strategyId, body.stopLoss(), body.target());
		return get(userId, strategyId);
	}

	/** Closes every leg: the sold ones first. Always allowed, as for a position. */
	public StrategyView exit(long userId, long strategyId) {
		manager.exitStrategy(userId, strategyId);
		return get(userId, strategyId);
	}

	private List<StrategyView> view(List<OptionStrategy> found) {
		Map<Long, List<TradePlan>> legs = found.isEmpty() ? Map.of()
				: plans.findByStrategyIdInOrderById(found.stream().map(OptionStrategy::getId).toList()).stream()
						.collect(Collectors.groupingBy(TradePlan::getStrategyId));
		return found.stream().map(strategy -> StrategyView.of(strategy,
				legs.getOrDefault(strategy.getId(), List.of()).stream().map(views::view).toList())).toList();
	}
}
