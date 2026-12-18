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

import com.algotrade.orderservice.broker.BrokerAdapter;
import com.algotrade.orderservice.broker.Brokers;
import com.algotrade.orderservice.broker.OrderUpdateListener;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.paper.PaperExchange;
import com.algotrade.orderservice.paper.PaperOrder;
import com.algotrade.orderservice.paper.PaperOrderRepository;
import com.algotrade.orderservice.paper.PaperPriceBook;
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
	public final List<OrderEvent> events = new ArrayList<>();
	public final List<PaperOrder> paperBook = new ArrayList<>();
	public final PaperPriceBook prices = new PaperPriceBook(clock);
	public final PaperAccount account;
	public final OrderManager manager;
	public final PaperExchange paper;
	private final AtomicLong ids = new AtomicLong();

	public TradingHarness(BrokerAdapter... others) {
		PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
		when(txManager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
		TransactionTemplate transactions = new TransactionTemplate(txManager);

		account = BeanUtils.instantiateClass(PaperAccount.class);
		ReflectionTestUtils.setField(account, "userId", USER);
		account.reset(new BigDecimal("1000000"), clock.instant());
		PaperAccounts accounts = mock(PaperAccounts.class);
		when(accounts.locked(anyLong())).thenReturn(account);

		OrderEventRepository eventRepo = mock(OrderEventRepository.class);
		when(eventRepo.save(any(OrderEvent.class))).thenAnswer(call -> saved(events, call.getArgument(0)));
		Journal journal = new Journal(eventRepo, clock);

		@SuppressWarnings("unchecked")
		ObjectProvider<OrderUpdateListener> listener = mock(ObjectProvider.class);
		paper = new PaperExchange(paperRepository(), prices, transactions, clock, listener);

		List<BrokerAdapter> adapters = new ArrayList<>(List.of(others));
		adapters.add(paper);
		manager = new OrderManager(new Brokers(adapters), planRepository(), orderRepository(), accounts, journal, clock,
				transactions);
		when(listener.getObject()).thenReturn(manager);
		manager.markReady();
	}

	// ---------------------------------------------------------------- driving

	/** Submits an approved plan of {@code quantity} at {@code entry} (the engine's decision is given). */
	public long submit(String broker, Side side, EntryType type, String entry, String stop, String target, int quantity,
			String clientKey) {
		PlanRequest request = new PlanRequest(broker, "NSE:INFY", side, type,
				type == EntryType.LIMIT ? new BigDecimal(entry) : null, new BigDecimal(stop), new BigDecimal(target),
				quantity, "a reason here");
		BigDecimal risk = new BigDecimal(entry).subtract(new BigDecimal(stop)).abs().multiply(BigDecimal.valueOf(quantity));
		return manager.submit(USER, request, clientKey,
				a -> new Decision(true, quantity, new BigDecimal(entry), risk, List.of()));
	}

	/** Sets the paper price, which fills what it reaches. */
	public void price(String last) {
		prices.update("NSE:INFY", new BigDecimal(last));
		paper.onPrice("NSE:INFY", new BigDecimal(last));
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

	private TradePlanRepository planRepository() {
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
		return repo;
	}

	private BrokerOrderRepository orderRepository() {
		BrokerOrderRepository repo = mock(BrokerOrderRepository.class);
		when(repo.save(any(BrokerOrder.class))).thenAnswer(call -> saved(orders, call.getArgument(0)));
		when(repo.findById(anyLong())).thenAnswer(call -> find(orders, call.getArgument(0)));
		when(repo.userIdOf(anyLong())).thenAnswer(call -> find(orders, call.getArgument(0)).map(BrokerOrder::getUserId));
		when(repo.findByTag(anyString())).thenAnswer(call -> orders.stream()
				.filter(o -> o.getTag().equals(call.getArgument(0))).findFirst());
		when(repo.findByPlanIdOrderById(anyLong())).thenAnswer(call -> ordersOf(call.getArgument(0)));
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

	private PaperOrderRepository paperRepository() {
		PaperOrderRepository repo = mock(PaperOrderRepository.class);
		when(repo.save(any(PaperOrder.class))).thenAnswer(call -> saved(paperBook, call.getArgument(0)));
		when(repo.lock(anyLong())).thenAnswer(call -> find(paperBook, call.getArgument(0)));
		when(repo.findByTagAndUserId(anyString(), anyLong())).thenAnswer(call -> paperBook.stream()
				.filter(o -> o.getTag().equals(call.getArgument(0))).findFirst());
		when(repo.openOn(anyString())).thenAnswer(call -> paperBook.stream()
				.filter(o -> o.getInstrument().equals(call.getArgument(0)) && o.getStatus() == PaperOrder.Status.OPEN)
				.map(PaperOrder::getId).toList());
		return repo;
	}

	private static <T> Optional<T> find(List<T> table, long id) {
		return table.stream().filter(e -> Long.valueOf(id).equals(ReflectionTestUtils.getField(e, "id"))).findFirst();
	}
}
