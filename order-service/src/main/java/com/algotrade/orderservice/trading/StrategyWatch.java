package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongConsumer;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.PriceRead;
import com.algotrade.orderservice.config.StrategyProperties;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * Watches the open strategies' combined profit against their stop-loss and target, and closes every leg when one is
 * reached. Exchanges have no order for that, so it is AlgoTrade that watches: while it is not running, or the prices
 * cannot be read (the trader is told, once), nothing closes them.
 * <p>
 * The same job closes a strategy that is not whole in time, and tries again to close legs that are left.
 */
@Component
public class StrategyWatch {

	private static final Logger log = LoggerFactory.getLogger(StrategyWatch.class);
	private static final Limit DUE_AT_ONCE = Limit.of(100);

	/** Those whose prices one call reads. */
	private record Account(long userId, String brokerCode) {}

	private final OrderManager manager;
	private final OptionStrategyRepository strategies;
	private final TradePlanRepository plans;
	private final BrokerRegistry brokers;
	private final Journal journal;
	private final StrategyProperties settings;
	private final MarketHours market;
	private final Clock clock;
	/** When a strategy's prices were last all there; keyed by side and id ({@link ModeContext#key}). */
	private final Map<String, Instant> watchedAt = new ConcurrentHashMap<>();
	/** Those whose trader was told that nothing watches them. */
	private final Map<String, Instant> told = new ConcurrentHashMap<>();

	public StrategyWatch(OrderManager manager, OptionStrategyRepository strategies, TradePlanRepository plans,
			BrokerRegistry brokers, Journal journal, StrategyProperties settings, MarketHours market, Clock clock) {
		this.manager = manager;
		this.strategies = strategies;
		this.plans = plans;
		this.brokers = brokers;
		this.journal = journal;
		this.settings = settings;
		this.market = market;
		this.clock = clock;
	}

	@Scheduled(fixedDelayString = "${app.trading.strategies.check-every:2000}")
	public void tick() {
		if (!manager.isReady()) {
			return;
		}
		for (TradingMode mode : TradingMode.values()) {
			try {
				ModeContext.run(mode, this::tickHere);
			} catch (RuntimeException e) {
				log.error("Watching the {} strategies failed; the next tick tries again", mode, e);
			}
		}
	}

	private void tickHere() {
		Instant now = clock.instant();
		strategies.due(now, DUE_AT_ONCE).forEach(id -> attempt(id, "closing it in time", manager::strategyOverdue));
		List<OptionStrategy> watched = strategies.findByStatusOrderById(StrategyStatus.OPEN).stream()
				.filter(OptionStrategy::isWatched).toList();
		if (watched.isEmpty()) {
			return;
		}
		Map<Long, List<TradePlan>> legs = plans.findByStrategyIdInOrderById(watched.stream().map(OptionStrategy::getId).toList())
				.stream().collect(Collectors.groupingBy(TradePlan::getStrategyId));
		Map<Account, List<OptionStrategy>> trading = watched.stream()
				.filter(strategy -> trades(legs.getOrDefault(strategy.getId(), List.of()), now))
				.collect(Collectors.groupingBy(strategy -> new Account(strategy.getUserId(), strategy.getBrokerCode())));
		trading.forEach((account, theirs) -> watch(account, theirs, legs, now));
	}

	private void watch(Account account, List<OptionStrategy> theirs, Map<Long, List<TradePlan>> legs, Instant now) {
		List<String> instruments = theirs.stream().flatMap(strategy -> legs.get(strategy.getId()).stream())
				.filter(leg -> leg.getStatus() == PlanStatus.OPEN).map(TradePlan::getInstrument).distinct().toList();
		PriceRead read = brokers.find(account.brokerCode()).map(broker -> broker.prices().read(account.userId(), instruments))
				.orElse(new PriceRead(Map.of(), account.brokerCode() + " is not switched on here", false));
		for (OptionStrategy strategy : theirs) {
			String key = ModeContext.key(strategy.getId());
			Optional<BigDecimal> profit = profit(legs.get(strategy.getId()), read.quotes(), now);
			if (profit.isEmpty()) {
				unwatched(strategy, legs.get(strategy.getId()).getFirst(), key, read.note(), now);
				continue;
			}
			watchedAt.put(key, now);
			told.remove(key);
			reached(strategy, profit.get());
		}
	}

	private void reached(OptionStrategy strategy, BigDecimal profit) {
		if (strategy.getStopLoss() != null && profit.compareTo(strategy.getStopLoss().negate()) <= 0) {
			attempt(strategy.getId(), "its stop-loss", id -> manager.strategyReached(id, ExitReason.STOP,
					"The combined loss is ₹" + profit.negate() + ", past its stop-loss of ₹" + strategy.getStopLoss() + "."));
		} else if (strategy.getTarget() != null && profit.compareTo(strategy.getTarget()) >= 0) {
			attempt(strategy.getId(), "its target", id -> manager.strategyReached(id, ExitReason.TARGET,
					"The combined profit is ₹" + profit + ", its target of ₹" + strategy.getTarget() + " reached."));
		}
	}

	/** What the legs made so far, closed ones as they closed; empty when an open one has no price of now. */
	private Optional<BigDecimal> profit(List<TradePlan> legs, Map<String, DayQuote> quotes, Instant now) {
		BigDecimal total = BigDecimal.ZERO;
		for (TradePlan leg : legs) {
			if (leg.getStatus() != PlanStatus.OPEN) {
				total = total.add(leg.getRealizedPnl() == null ? BigDecimal.ZERO : leg.getRealizedPnl());
				continue;
			}
			DayQuote quote = quotes.get(leg.getInstrument());
			if (quote == null || quote.at().isBefore(now.minus(settings.unwatchedAfter()))) {
				return Optional.empty();
			}
			total = total.add(leg.profitAt(quote.lastPrice()));
		}
		return Optional.of(total);
	}

	/** Its trader is told once when it has not been watched for a while. */
	private void unwatched(OptionStrategy strategy, TradePlan leg, String key, String why, Instant now) {
		Instant since = watchedAt.computeIfAbsent(key, missing -> now);
		if (now.isBefore(since.plus(settings.unwatchedAfter())) || told.putIfAbsent(key, now) != null) {
			return;
		}
		journal.alert(strategy.getUserId(), leg.getId(), null, JournalEvent.STRATEGY_UNWATCHED, "The stop-loss and target of "
				+ strategy.getName() + " are not watched: there are no live prices of its legs"
				+ (why == null ? "" : " (" + why + ")") + ". Watch it yourself, or log in to your broker.");
	}

	/** Whether the exchange of the legs trades now: prices stand still otherwise. */
	private boolean trades(List<TradePlan> legs, Instant now) {
		return !legs.isEmpty() && market.isOpen(legs.getFirst().getInstrument(), now);
	}

	private void attempt(long strategyId, String what, LongConsumer action) {
		try {
			action.accept(strategyId);
		} catch (RuntimeException e) {
			log.error("Strategy {}: {} failed; the next tick tries again", ModeContext.key(strategyId), what, e);
		}
	}
}
