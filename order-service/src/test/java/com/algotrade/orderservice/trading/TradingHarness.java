package com.algotrade.orderservice.trading;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.OrderRateGate;
import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.port.OrderUpdates;
import com.algotrade.orderservice.charges.ChargesService;
import com.algotrade.orderservice.config.ProtectionProperties;
import com.algotrade.orderservice.config.StrategyProperties;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanPrices;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.paper.PaperBroker;
import com.algotrade.orderservice.paper.PaperMargins;
import com.algotrade.orderservice.paper.PaperExchange;
import com.algotrade.orderservice.paper.PaperLedger;
import com.algotrade.orderservice.paper.PaperOrder;
import com.algotrade.orderservice.paper.PaperOrderRepository;
import com.algotrade.orderservice.paper.PaperPriceBook;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.paper.PaperProperties;
import com.algotrade.orderservice.support.MutableClock;

/**
 * The real {@link OrderManager}, {@link Journal} and {@link PaperExchange} over in-memory tables,
 * for tests of whole order flows without a database. Transactions are no-ops here; the ordering
 * and locking they give are tested against PostgreSQL end to end.
 */
public class TradingHarness {

	public static final long USER = 7;

	public final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	public final List<TradePlan> plans = new ArrayList<>();
	public final List<BrokerOrder> orders = new ArrayList<>();
	public final List<OrderChange> changes = new ArrayList<>();
	public final List<GttTrigger> gtts = new ArrayList<>();
	public final List<OptionStrategy> strategies = new ArrayList<>();
	public final List<OrderEvent> events = new ArrayList<>();
	/** What the journal told those who follow the trading live. */
	public final List<Object> changesSeen = new ArrayList<>();
	public final List<PaperOrder> paperBook = new ArrayList<>();
	public final PaperPriceBook prices = new PaperPriceBook(clock);
	public final PaperAccount account;
	public final OrderManager manager;
	public final PaperExchange paper;
	public final Journal journal;
	public final BrokerRegistry registry;
	/** The charges engine, mocked: no charges unless a test says otherwise. */
	public final ChargesService charges = mock(ChargesService.class);
	/** Contracts stop trading at the defaults (NFO 15:30). */
	public final ExpiryHours expiries = new ExpiryHours(com.algotrade.orderservice.config.ExpiryProperties.defaults(),
			new com.algotrade.orderservice.config.TradingProperties(ZoneId.of("Asia/Kolkata")));
	private final AtomicLong ids = new AtomicLong();

	/** @param others more brokers: a {@link ScriptedBroker}, or a {@link Broker} as it is */
	public TradingHarness(Object... others) {
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
		when(txManager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
		TransactionTemplate transactions = new TransactionTemplate(txManager);

		account = BeanUtils.instantiateClass(PaperAccount.class);
		ReflectionTestUtils.setField(account, "userId", USER);
		account.reset(new BigDecimal("1000000"), clock.instant());
		PaperAccounts accounts = mock(PaperAccounts.class);
		when(accounts.locked(anyLong())).thenReturn(account);
		when(accounts.slippagePercent(anyLong())).thenAnswer(call -> account.getSlippagePercent());
		when(charges.record(any(), any())).thenReturn(new ChargesService.Recorded(BigDecimal.ZERO, List.of()));
		when(charges.settle(any(), any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
				.thenReturn(new ChargesService.Settled(BigDecimal.ZERO,
						com.algotrade.orderservice.charges.ExpirySettlement.Outcome.SETTLED, "No charges."));

		OrderEventRepository eventRepo = mock(OrderEventRepository.class);
		when(eventRepo.save(any(OrderEvent.class))).thenAnswer(call -> saved(events, call.getArgument(0)));
		journal = new Journal(eventRepo, changesSeen::add, clock);

		@SuppressWarnings("unchecked")
		ObjectProvider<OrderUpdates> listener = mock(ObjectProvider.class);
		paper = new PaperExchange(paperRepository(), prices, transactions, clock, listener, accounts);

		PaperProperties paperProperties = new PaperProperties(new BigDecimal("1000000"), null, null);
		PaperPrices paperPrices = new PaperPrices(code -> Optional.empty(), prices, paperProperties, clock);
		List<Broker> brokers = new ArrayList<>();
		for (Object other : others) {
			brokers.add(switch (other) {
				case ScriptedBroker scripted -> scripted.broker();
				case Broker broker -> broker;
				default -> throw new IllegalArgumentException("Not a broker: " + other);
			});
		}
		brokers.add(PaperBroker.create(paperProperties, paper, paperPrices,
				new PaperMargins(code -> Optional.empty(), paperProperties), accounts, transactions));
		registry = new BrokerRegistry(brokers);
		PaperLedger ledger = new PaperLedger(accounts);
		manager = new OrderManager(registry, planRepository(), orderRepository(), changeRepository(),
				gttRepository(), strategyRepository(), ProtectionProperties.defaults(), StrategyProperties.defaults(), accounts,
				mock(AccountLocks.class), journal, clock, transactions, charges,
				event -> {
					if (event instanceof PlanMoney money) {
						ledger.on(money); // as Spring delivers it: on this thread, in the plan's transaction
					}
				}, OrderRateGate.open(), expiries);
		when(listener.getObject()).thenReturn(manager);
		manager.markReady();
	}

	// ---------------------------------------------------------------- driving

	/** Submits an approved plan of {@code quantity} at {@code entry} (the engine's decision is given). */
	public long submit(String broker, Side side, EntryType type, String entry, String stop, String target, int quantity,
			String clientKey) {
		return submit(broker, side, type, entry, stop, target, quantity, clientKey, EntryChoices.NONE);
	}

	/** The same, with the entry's product, variety and validity as chosen (null: regular CNC for the day). */
	public long submit(String broker, Side side, EntryType type, String entry, String stop, String target, int quantity,
			String clientKey, EntryChoices choices) {
		PlanRequest request = new PlanRequest(broker, "NSE:INFY", side, type,
				new BigDecimal(entry), new BigDecimal(stop), new BigDecimal(target), quantity, choices);
		BigDecimal risk = new BigDecimal(entry).subtract(new BigDecimal(stop)).abs().multiply(BigDecimal.valueOf(quantity));
		return manager.submit(USER, request, clientKey, judgedAt(new BigDecimal(entry), null),
				a -> new Decision(true, quantity, new BigDecimal(entry), risk, List.of()));
	}

	/** Judged at {@code last}, on a ₹0.05 tick; {@code snapshot} null: shares. */
	private static PlanFacts judgedAt(BigDecimal last, InstrumentSnapshot snapshot) {
		return new PlanFacts(last, new BigDecimal("0.05"), snapshot, null, null);
	}

	/** The same as {@link #submit}, for a trader whose stop must be at the broker {@code seconds} after the fill. */
	public long submitWithStopWithin(int seconds, String broker, String entry, String stop, String target, int quantity) {
		PlanRequest request = new PlanRequest(broker, "NSE:INFY", Side.LONG, EntryType.MARKET, new BigDecimal(entry),
				new BigDecimal(stop), new BigDecimal(target), quantity, EntryChoices.NONE);
		BigDecimal risk = new BigDecimal(entry).subtract(new BigDecimal(stop)).multiply(BigDecimal.valueOf(quantity));
		return manager.submit(USER, request, null,
				new PlanFacts(new BigDecimal(entry), new BigDecimal("0.05"), null, null, seconds),
				a -> new Decision(true, quantity, new BigDecimal(entry), risk, List.of()));
	}

	/** An approved stop-loss entry: SL with its {@code limit}, or SL_M (null). */
	public long submitStopEntry(String broker, Side side, String trigger, String limit, String stop, String target,
			int quantity) {
		EntryType type = limit == null ? EntryType.SL_M : EntryType.SL;
		PlanRequest request = new PlanRequest(broker, "NSE:INFY", side, type, decimal(limit), new BigDecimal(trigger),
				new BigDecimal(stop), new BigDecimal(target), quantity, EntryChoices.NONE);
		BigDecimal judged = request.judgedPrice(null);
		BigDecimal risk = judged.subtract(new BigDecimal(stop)).abs().multiply(BigDecimal.valueOf(quantity));
		return manager.submit(USER, request, null, judgedAt(judged, null),
				a -> new Decision(true, quantity, judged, risk, List.of()));
	}

	/**
	 * An approved plan on a future or option {@code instrument} with its {@code snapshot}, at market (filled
	 * at the paper price): the engine's decision is given.
	 */
	public long submitContract(String broker, String instrument, InstrumentSnapshot snapshot, Side side, String last,
			String stop,
			String target, int quantity, EntryChoices choices) {
		PlanRequest request = new PlanRequest(broker, instrument, side, EntryType.MARKET, null, new BigDecimal(stop),
				new BigDecimal(target), quantity, choices);
		BigDecimal risk = new BigDecimal(last).subtract(new BigDecimal(stop)).abs().multiply(BigDecimal.valueOf(quantity));
		return manager.submit(USER, request, null, judgedAt(new BigDecimal(last), snapshot),
				a -> new Decision(true, quantity, new BigDecimal(last), risk, List.of()));
	}

	/** Converts the open position; it sets aside the same money in the new product. */
	public void convert(long planId, Product to) {
		convert(planId, to, plan(planId).getBlockedAmount());
	}

	/** Converts the open position, which sets aside {@code margin} in the new product. */
	public void convert(long planId, Product to, BigDecimal margin) {
		manager.convert(USER, planId, to, (plan, account) -> margin);
	}

	/** Sets the paper price of {@code instrument}, which fills what it reaches. */
	public void price(String instrument, String last) {
		prices.typed(USER, instrument, new BigDecimal(last));
		paper.onPrice(USER, instrument, new BigDecimal(last));
	}

	/** The same, judged at {@code last} (a GTT entry is sent with the last price). */
	public long submitAt(String last, String broker, Side side, String entry, String stop, String target, int quantity,
			EntryChoices choices) {
		PlanRequest request = new PlanRequest(broker, "NSE:INFY", side, EntryType.LIMIT, new BigDecimal(entry),
				new BigDecimal(stop), new BigDecimal(target), quantity, choices);
		BigDecimal risk = new BigDecimal(entry).subtract(new BigDecimal(stop)).abs().multiply(BigDecimal.valueOf(quantity));
		return manager.submit(USER, request, null, judgedAt(new BigDecimal(last), null),
				a -> new Decision(true, quantity, new BigDecimal(entry), risk, List.of()));
	}

	public List<GttTrigger> gttsOf(long planId) {
		return gtts.stream().filter(g -> g.getPlanId() == planId).toList();
	}

	public GttTrigger gtt(long planId, GttTrigger.Role role) {
		return gttsOf(planId).stream().filter(g -> g.getRole() == role).reduce((a, b) -> b).orElseThrow();
	}

	/** Sets the paper price, which fills what it reaches. */
	public void price(String last) {
		prices.typed(USER, "NSE:INFY", new BigDecimal(last));
		paper.onPrice(USER, "NSE:INFY", new BigDecimal(last));
	}

	// ---------------------------------------------------------------- reading

	public TradePlan plan(long id) {
		return plans.stream().filter(p -> p.getId() == id).findFirst().orElseThrow();
	}

	public List<BrokerOrder> ordersOf(long planId) {
		return orders.stream().filter(o -> o.getPlanId() == planId).toList();
	}

	public BrokerOrder order(long planId, OrderRole role) {
		return ordersOf(planId).stream().filter(o -> o.getRole() == role).reduce((a, b) -> b).orElseThrow();
	}

	public List<String> eventTypes(long planId) {
		return events.stream().filter(e -> e.getPlanId() == planId).map(OrderEvent::getType).toList();
	}

	/** What replaying the plan's journal disagrees with in the tables (empty: they agree). */
	public List<String> journalDifferences(long planId) {
		List<OrderEvent> mine = events.stream().filter(e -> e.getPlanId() == planId).toList();
		return JournalReplay.differences(JournalReplay.replay(mine), plan(planId), ordersOf(planId));
	}

	// ---------------------------------------------------------------- in-memory tables

	private <T> T saved(List<T> table, T entity) {
		if (ReflectionTestUtils.getField(entity, "id") == null) {
			ReflectionTestUtils.setField(entity, "id", ids.incrementAndGet());
			table.add(entity);
		}
		return entity;
	}

	/** The plans table, as the order manager reads it. */
	public TradePlanRepository planRepository() {
		TradePlanRepository repo = mock(TradePlanRepository.class);
		when(repo.save(any(TradePlan.class))).thenAnswer(call -> saved(plans, call.getArgument(0)));
		when(repo.findById(anyLong())).thenAnswer(call -> find(plans, call.getArgument(0)));
		when(repo.findByIdAndUserId(anyLong(), anyLong())).thenAnswer(call -> find(plans, call.getArgument(0)));
		when(repo.findByUserIdAndClientKey(anyLong(), anyString())).thenAnswer(call -> plans.stream()
				.filter(p -> Objects.equals(p.getClientKey(), call.getArgument(1))).findFirst());
		when(repo.findByUserIdAndStatus(anyLong(), any())).thenAnswer(call -> plans.stream()
				.filter(p -> p.getStatus() == call.getArgument(1)).toList());
		when(repo.findByStatus(any())).thenAnswer(call -> plans.stream()
				.filter(p -> p.getStatus() == call.getArgument(0)).toList());
		when(repo.findByExpiryLessThanEqualAndStatusInOrderById(any(), any())).thenAnswer(call -> plans.stream()
				.filter(p -> p.getExpiry() != null && !p.getExpiry().isAfter(call.getArgument(0))
						&& ((java.util.Collection<?>) call.getArgument(1)).contains(p.getStatus())).toList());
		when(repo.findByProductAndStatusIn(any(), any())).thenAnswer(call -> plans.stream()
				.filter(p -> p.getProduct() == call.getArgument(0)
						&& ((java.util.Collection<?>) call.getArgument(1)).contains(p.getStatus()))
				.toList());
		when(repo.findByStrategyIdOrderById(anyLong())).thenAnswer(call -> legsOf(call.getArgument(0)));
		when(repo.findByStrategyIdInOrderById(any())).thenAnswer(call -> plans.stream().filter(p -> p.isLeg()
				&& ((Collection<?>) call.getArgument(0)).contains(p.getStrategyId())).toList());
		when(repo.recentAndActive(anyLong(), any(), any())).thenAnswer(call -> List.copyOf(plans));
		return repo;
	}

	public List<TradePlan> legsOf(long strategyId) {
		return plans.stream().filter(p -> Long.valueOf(strategyId).equals(p.getStrategyId())).toList();
	}

	public OptionStrategy strategy(long id) {
		return strategies.stream().filter(s -> s.getId() == id).findFirst().orElseThrow();
	}

	/** The strategies table, as the order manager and the watcher read it. */
	public OptionStrategyRepository strategyRepository() {
		OptionStrategyRepository repo = mock(OptionStrategyRepository.class);
		when(repo.save(any(OptionStrategy.class))).thenAnswer(call -> saved(strategies, call.getArgument(0)));
		when(repo.findById(anyLong())).thenAnswer(call -> find(strategies, call.getArgument(0)));
		when(repo.findByIdAndUserId(anyLong(), anyLong())).thenAnswer(call -> find(strategies, call.getArgument(0))
				.filter(s -> s.getUserId() == (long) call.getArgument(1)));
		when(repo.userIdOf(anyLong())).thenAnswer(call -> find(strategies, call.getArgument(0)).map(OptionStrategy::getUserId));
		when(repo.findByUserIdAndClientKey(anyLong(), anyString())).thenAnswer(call -> strategies.stream()
				.filter(s -> s.getClientKey().equals(call.getArgument(1))).findFirst());
		when(repo.findByStatusOrderById(any())).thenAnswer(call -> strategies.stream()
				.filter(s -> s.getStatus() == call.getArgument(0) && side(s) == ModeContext.require()).toList());
		when(repo.due(any(), any())).thenAnswer(call -> strategies.stream().filter(s -> s.getDueAt() != null
				&& !s.getDueAt().isAfter(call.getArgument(0)) && side(s) == ModeContext.require())
				.map(OptionStrategy::getId).toList());
		when(repo.findByUserIdAndStatusInOrderByIdDesc(anyLong(), any())).thenAnswer(call -> strategies.reversed().stream()
				.filter(s -> ((Collection<?>) call.getArgument(1)).contains(s.getStatus())).toList());
		return repo;
	}

	/** Each side has a table of its own. */
	private static TradingMode side(OptionStrategy strategy) {
		return TradingMode.of(strategy.getBrokerCode());
	}

	/** Asks for new prices, with a review that passes (the engine's rules are tested on their own). */
	public void change(long planId, String entry, String stop, String target, String clientKey) {
		change(planId, new PlanPrices(decimal(entry), null, decimal(stop), decimal(target)), clientKey);
	}

	public void change(long planId, PlanPrices asked, String clientKey) {
		manager.change(USER, planId, asked, clientKey, null, plan -> List.of());
	}

	private static BigDecimal decimal(String value) {
		return value == null ? null : new BigDecimal(value);
	}

	public List<OrderChange> changesOf(long planId) {
		return changes.stream().filter(c -> c.getPlanId() == planId).toList();
	}

	private OrderChangeRepository changeRepository() {
		OrderChangeRepository repo = mock(OrderChangeRepository.class);
		when(repo.save(any(OrderChange.class))).thenAnswer(call -> saved(changes, call.getArgument(0)));
		when(repo.findById(anyLong())).thenAnswer(call -> find(changes, call.getArgument(0)));
		when(repo.userIdOf(anyLong())).thenAnswer(call -> find(changes, call.getArgument(0)).map(OrderChange::getUserId));
		when(repo.findByUserIdAndClientKey(anyLong(), anyString())).thenAnswer(call -> changes.stream()
				.filter(c -> c.getUserId() == (long) call.getArgument(0) && c.getClientKey().equals(call.getArgument(1)))
				.toList());
		when(repo.findByPlanIdAndStateIn(anyLong(), any())).thenAnswer(call -> {
			Collection<OrderChange.State> states = call.getArgument(1);
			return changes.stream().filter(c -> c.getPlanId() == (long) call.getArgument(0) && states.contains(c.getState()))
					.toList();
		});
		when(repo.findByOrderIdAndStateIn(anyLong(), any())).thenAnswer(call -> {
			Collection<OrderChange.State> states = call.getArgument(1);
			return changes.stream().filter(c -> c.getOrderId() == (long) call.getArgument(0) && states.contains(c.getState()))
					.toList();
		});
		return repo;
	}

	/** The orders table, as the order manager reads it. */
	public BrokerOrderRepository orderRepository() {
		BrokerOrderRepository repo = mock(BrokerOrderRepository.class);
		when(repo.save(any(BrokerOrder.class))).thenAnswer(call -> saved(orders, call.getArgument(0)));
		when(repo.findById(anyLong())).thenAnswer(call -> find(orders, call.getArgument(0)));
		when(repo.userIdOf(anyLong())).thenAnswer(call -> find(orders, call.getArgument(0)).map(BrokerOrder::getUserId));
		when(repo.findByTag(anyString())).thenAnswer(call -> orders.stream()
				.filter(o -> o.getTag().equals(call.getArgument(0))).findFirst());
		when(repo.findByPlanIdOrderById(anyLong())).thenAnswer(call -> ordersOf(call.getArgument(0)));
		when(repo.findFirstByBrokerCodeAndBrokerOrderId(anyString(), anyString())).thenAnswer(call -> orders.stream()
				.filter(o -> o.getBrokerCode().equals(call.getArgument(0))
						&& call.getArgument(1).equals(o.getBrokerOrderId())).findFirst());
		when(repo.findByPlanIdAndStatusIn(anyLong(), any())).thenAnswer(call -> {
			Collection<OrderStatus> statuses = call.getArgument(1);
			return ordersOf(call.getArgument(0)).stream().filter(o -> statuses.contains(o.getStatus())).toList();
		});
		when(repo.findByBrokerCodeAndStatusIn(anyString(), any())).thenAnswer(call -> {
			Collection<OrderStatus> statuses = call.getArgument(1);
			return orders.stream().filter(o -> o.getBrokerCode().equals(call.getArgument(0))
					&& statuses.contains(o.getStatus())).toList();
		});
		return repo;
	}

	private GttTriggerRepository gttRepository() {
		GttTriggerRepository repo = mock(GttTriggerRepository.class);
		when(repo.save(any(GttTrigger.class))).thenAnswer(call -> saved(gtts, call.getArgument(0)));
		when(repo.findById(anyLong())).thenAnswer(call -> find(gtts, call.getArgument(0)));
		when(repo.userIdOf(anyLong())).thenAnswer(call -> find(gtts, call.getArgument(0)).map(GttTrigger::getUserId));
		when(repo.findByPlanIdOrderById(anyLong())).thenAnswer(call -> gttsOf(call.getArgument(0)));
		when(repo.findByPlanIdAndStateIn(anyLong(), any())).thenAnswer(call -> {
			Collection<GttTrigger.State> states = call.getArgument(1);
			return gttsOf(call.getArgument(0)).stream().filter(g -> states.contains(g.getState())).toList();
		});
		when(repo.findByUserIdAndStateIn(anyLong(), any())).thenAnswer(call -> {
			Collection<GttTrigger.State> states = call.getArgument(1);
			return gtts.stream().filter(g -> states.contains(g.getState())).toList();
		});
		return repo;
	}

	private PaperOrderRepository paperRepository() {
		PaperOrderRepository repo = mock(PaperOrderRepository.class);
		when(repo.save(any(PaperOrder.class))).thenAnswer(call -> saved(paperBook, call.getArgument(0)));
		when(repo.lock(anyLong())).thenAnswer(call -> find(paperBook, call.getArgument(0)));
		when(repo.findByTagAndUserId(anyString(), anyLong())).thenAnswer(call -> paperBook.stream()
				.filter(o -> o.getTag().equals(call.getArgument(0))).findFirst());
		when(repo.openOn(anyString(), anyLong())).thenAnswer(call -> paperBook.stream()
				.filter(o -> o.getInstrument().equals(call.getArgument(0)) && o.getUserId() == (long) call.getArgument(1)
						&& o.getStatus() == PaperOrder.Status.OPEN)
				.map(PaperOrder::getId).toList());
		when(repo.waiting()).thenAnswer(call -> paperBook.stream().filter(o -> o.getStatus() == PaperOrder.Status.OPEN)
				.map(o -> new PaperOrderRepository.Waiting(o.getUserId(), o.getInstrument())).distinct().toList());
		return repo;
	}

	private static <T> Optional<T> find(List<T> table, long id) {
		return table.stream().filter(e -> Long.valueOf(id).equals(ReflectionTestUtils.getField(e, "id"))).findFirst();
	}
}
