package com.algotrade.orderservice.basket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.algotrade.orderservice.basket.BasketDtos.BasketBody;
import com.algotrade.orderservice.basket.BasketDtos.CheckView;
import com.algotrade.orderservice.basket.BasketDtos.ItemBody;
import com.algotrade.orderservice.basket.BasketDtos.ItemEntry;
import com.algotrade.orderservice.basket.BasketDtos.Outcome;
import com.algotrade.orderservice.basket.BasketDtos.PlaceView;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.broker.model.BasketMargin;
import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Layer;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.paper.PaperProperties;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.trading.OrderRole;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.orderservice.trading.OrderType;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradePlanRepository;
import com.algotrade.orderservice.trading.TradingDtos.OrderView;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.orderservice.trading.PlanService;
import com.algotrade.orderservice.trading.PortfolioService;

/**
 * Baskets: saved whole, checked item by item with the margin priced together, and placed in order,
 * stopping at the first item refused or failed so a hedge is never left half placed blindly.
 */
class BasketServiceTest {

	static final long USER = 7;
	static final Set<String> ROLES = Set.of("ROLE_TRADER");
	static final Instant NOW = Instant.parse("2026-12-22T05:00:00Z");

	final PlanService trading = mock(PlanService.class);
	final PortfolioService portfolio = mock(PortfolioService.class);
	final BasketRepository repo = mock(BasketRepository.class);
	final TradePlanRepository plans = mock(TradePlanRepository.class);
	final List<Basket> saved = new ArrayList<>();
	final AtomicLong ids = new AtomicLong(100);
	BasketService service;

	@BeforeEach
	void setUp() {
		PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
		when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
		when(repo.save(any(Basket.class))).thenAnswer(call -> store(call.getArgument(0)));
		when(repo.saveAndFlush(any(Basket.class))).thenAnswer(call -> store(call.getArgument(0)));
		when(repo.findByIdAndUserId(anyLong(), eq(USER))).thenAnswer(call -> saved.stream()
				.filter(b -> b.getId() == (long) call.getArgument(0)).findFirst());
		when(repo.findByUserIdOrderByName(USER)).thenAnswer(call -> List.copyOf(saved));
		when(repo.countByUserId(USER)).thenAnswer(call -> (long) saved.size());
		when(plans.findByUserIdAndClientKey(anyLong(), anyString())).thenReturn(Optional.empty());
		when(trading.resolve(any())).thenAnswer(call -> {
			PlanRequest r = call.getArgument(0);
			return r.with(new com.algotrade.orderservice.broker.model.EntryChoices(Product.MIS,
					com.algotrade.orderservice.broker.model.Variety.REGULAR, com.algotrade.orderservice.broker.model.Validity.DAY,
					null, null));
		});
		service = new BasketService(repo, plans, trading, portfolio, new BrokerSides(TestBrokers.registry(
				TestBrokers.paper(new PaperProperties(BigDecimal.ONE, null, null), mock(PaperPrices.class)),
				TestBrokers.live("ZERODHA", mock(BrokerPrices.class)))),
				Clock.fixed(NOW, ZoneId.of("Asia/Kolkata")), tx);
	}

	private Basket store(Basket basket) {
		if (basket.getId() == null) {
			ReflectionTestUtils.setField(basket, "id", ids.incrementAndGet());
			saved.add(basket);
		}
		for (BasketItem item : basket.getItems()) {
			if (item.getId() == null) {
				ReflectionTestUtils.setField(item, "id", ids.incrementAndGet());
			}
		}
		return basket;
	}

	static ItemBody item(String instrument, Side side, String entry) {
		return new ItemBody(instrument, side, EntryType.LIMIT, new BigDecimal(entry), null,
				new BigDecimal(entry).multiply(new BigDecimal(side == Side.LONG ? "0.98" : "1.02")),
				new BigDecimal(entry).multiply(new BigDecimal(side == Side.LONG ? "1.04" : "0.96")), 10, null, null, null,
				null, null);
	}

	private long basket(String broker, ItemBody... items) {
		List<ItemEntry> entries = Arrays.stream(items).map(i -> new ItemEntry(null, i)).toList();
		return service.create(USER, new BasketBody("Hedge " + ids.get(), broker, entries)).id();
	}

	private List<BasketItem> items(long basketId) {
		return saved.stream().filter(b -> b.getId() == basketId).findFirst().orElseThrow().getItems();
	}

	static PlanView plan(long id, PlanStatus status, List<Check> checks) {
		OrderView entry = new OrderView(id * 10, OrderRole.ENTRY, OrderSide.BUY, OrderType.LIMIT, 10, BigDecimal.ONE, null,
				OrderStatus.OPEN, null, null, "T" + id, null, null, false, 0, false);
		return new PlanView(id, "PAPER", "NSE:INFY", Side.LONG, EntryType.LIMIT, BigDecimal.ONE, null, BigDecimal.ONE,
				BigDecimal.TEN, 10, BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, status, null, null, null, null, null, null, NOW, checks,
				status == PlanStatus.REJECTED ? List.of() : List.of(entry), null, false, Product.MIS, null, null, null,
				null, List.of(), null, null, null, null);
	}

	static Decision approved(int quantity, String price) {
		return new Decision(true, quantity, new BigDecimal(price), BigDecimal.TEN, List.of());
	}

	// ---------------------------------------------------------------- placing

	@Test
	void itemsArePlacedInOrderEachUnderItsOwnKeyAndLinkedToTheirPlan() {
		long id = basket("PAPER", item("NSE:INFY", Side.LONG, "1500"), item("NSE:TCS", Side.SHORT, "3000"));
		List<BasketItem> items = items(id);
		when(trading.submit(eq(USER), eq(ROLES), any(), anyString()))
				.thenReturn(plan(1, PlanStatus.PENDING_ENTRY, List.of()), plan(2, PlanStatus.OPEN, List.of()));

		PlaceView view = service.place(USER, ROLES, id, "run-key-1");

		assertThat(view.complete()).isTrue();
		assertThat(view.results()).extracting(r -> r.outcome()).containsExactly(Outcome.PLACED, Outcome.PLACED);
		ArgumentCaptor<PlanRequest> sent = ArgumentCaptor.forClass(PlanRequest.class);
		ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
		verify(trading, org.mockito.Mockito.times(2)).submit(eq(USER), eq(ROLES), sent.capture(), keys.capture());
		assertThat(sent.getAllValues()).extracting(PlanRequest::instrument).containsExactly("NSE:INFY", "NSE:TCS");
		assertThat(sent.getAllValues()).allSatisfy(r -> assertThat(r.brokerCode()).isEqualTo("PAPER"));
		assertThat(keys.getAllValues()).containsExactly("run-key-1-" + items.get(0).getId(),
				"run-key-1-" + items.get(1).getId());
		assertThat(items.get(0).getPlanId()).isEqualTo(1L);
		assertThat(items.get(0).getOrderId()).isEqualTo(10L);
		assertThat(items.get(1).getPlanId()).isEqualTo(2L);
	}

	@Test
	void placingStopsAtTheFirstItemTheEngineRefuses() {
		long id = basket("PAPER", item("NSE:INFY", Side.LONG, "1500"), item("NSE:TCS", Side.SHORT, "3000"),
				item("NSE:ACC", Side.LONG, "2000"));
		Check failed = new Check("MAX_OPEN_POSITIONS", Layer.values()[0], false, "Too many open positions.");
		when(trading.submit(eq(USER), eq(ROLES), any(), anyString()))
				.thenReturn(plan(1, PlanStatus.OPEN, List.of()), plan(2, PlanStatus.REJECTED, List.of(failed)));

		PlaceView view = service.place(USER, ROLES, id, "run-key-2");

		assertThat(view.complete()).isFalse();
		assertThat(view.results()).extracting(r -> r.outcome())
				.containsExactly(Outcome.PLACED, Outcome.REFUSED, Outcome.NOT_SENT);
		assertThat(view.results().get(1).message()).isEqualTo("Too many open positions.");
		verify(trading, org.mockito.Mockito.times(2)).submit(anyLong(), any(), any(), anyString());
		assertThat(items(id).get(1).getPlanId()).isNull(); // a refused plan is not the item's
	}

	@Test
	void anItemThatCannotBeDecidedStopsThePlacing() {
		long id = basket("PAPER", item("NSE:INFY", Side.LONG, "1500"), item("NSE:TCS", Side.SHORT, "3000"));
		when(trading.submit(eq(USER), eq(ROLES), any(), anyString()))
				.thenThrow(new TradingException(TradingError.KILL_SWITCH, "The kill switch is on."));

		PlaceView view = service.place(USER, ROLES, id, "run-key-3");

		assertThat(view.results()).extracting(r -> r.outcome()).containsExactly(Outcome.FAILED, Outcome.NOT_SENT);
		assertThat(view.results().getFirst().code()).isEqualTo("KILL_SWITCH");
	}

	@Test
	void anItemWhosePlanIsStillOpenIsNotPlacedAgain() {
		long id = basket("PAPER", item("NSE:INFY", Side.LONG, "1500"), item("NSE:TCS", Side.SHORT, "3000"));
		items(id).get(0).placed(1, 10L, NOW);
		TradePlan open = mock(TradePlan.class);
		when(open.getId()).thenReturn(1L);
		when(open.getStatus()).thenReturn(PlanStatus.OPEN);
		when(plans.findAllById(any())).thenReturn(List.of(open));
		when(portfolio.plan(USER, 1L)).thenReturn(plan(1, PlanStatus.OPEN, List.of()));
		when(trading.submit(eq(USER), eq(ROLES), any(), anyString())).thenReturn(plan(2, PlanStatus.OPEN, List.of()));

		PlaceView view = service.place(USER, ROLES, id, "run-key-4");

		assertThat(view.results()).extracting(r -> r.outcome()).containsExactly(Outcome.ALREADY_PLACED, Outcome.PLACED);
		verify(trading, org.mockito.Mockito.times(1)).submit(anyLong(), any(), any(), anyString());
	}

	// ---------------------------------------------------------------- checking

	@Test
	void onPaperTheMarginIsEachTakenEntrysFullValue() {
		long id = basket("PAPER", item("NSE:INFY", Side.LONG, "1500"), item("NSE:TCS", Side.SHORT, "3000"));
		when(trading.check(eq(USER), eq(ROLES), any())).thenReturn(approved(10, "1500"),
				new Decision(false, 0, new BigDecimal("3000"), BigDecimal.ZERO, List.of()));
		when(trading.availableMargin(USER, ROLES, "PAPER")).thenReturn(new BigDecimal("20000"));

		CheckView view = service.check(USER, ROLES, id);

		assertThat(view.combined()).isEqualByComparingTo("15000");
		assertThat(view.benefit()).isEqualByComparingTo("0");
		assertThat(view.items().get(0).margin()).isEqualByComparingTo("15000");
		assertThat(view.items().get(1).margin()).isNull(); // refused: not priced
		assertThat(view.enough()).isTrue();
		verify(trading, never()).basketMargin(anyLong(), anyString(), any());
	}

	@Test
	void atZerodhaTheTakenItemsArePricedTogether() {
		long id = basket("ZERODHA", item("NFO:NIFTY26DEC24000CE", Side.SHORT, "120"),
				item("NFO:NIFTY26DEC24500CE", Side.LONG, "40"));
		when(trading.check(eq(USER), eq(ROLES), any())).thenReturn(approved(75, "120"), approved(75, "40"));
		when(trading.basketMargin(eq(USER), eq("ZERODHA"), any())).thenReturn(new BasketMargin(new BigDecimal("150000"),
				new BigDecimal("42000"), List.of(new BigDecimal("147000"), new BigDecimal("3000"))));
		when(trading.availableMargin(USER, ROLES, "ZERODHA")).thenReturn(new BigDecimal("40000"));

		CheckView view = service.check(USER, ROLES, id);

		@SuppressWarnings("unchecked")
		ArgumentCaptor<List<MarginOrder>> orders = ArgumentCaptor.forClass(List.class);
		verify(trading).basketMargin(eq(USER), eq("ZERODHA"), orders.capture());
		assertThat(orders.getValue()).extracting(MarginOrder::side).containsExactly(OrderSide.SELL, OrderSide.BUY);
		assertThat(orders.getValue()).allSatisfy(o -> {
			assertThat(o.quantity()).isEqualTo(75);
			assertThat(o.type()).isEqualTo(OrderType.LIMIT);
			assertThat(o.product()).isEqualTo(Product.MIS);
		});
		assertThat(view.separate()).isEqualByComparingTo("150000");
		assertThat(view.combined()).isEqualByComparingTo("42000");
		assertThat(view.benefit()).isEqualByComparingTo("108000");
		assertThat(view.items()).extracting(c -> c.margin()).containsExactly(new BigDecimal("147000"),
				new BigDecimal("3000"));
		assertThat(view.enough()).isFalse();
	}

	@Test
	void anUnreadableMarginOrAnUncheckableItemSaysWhy() {
		long id = basket("ZERODHA", item("NSE:INFY", Side.LONG, "1500"), item("NSE:TCS", Side.SHORT, "3000"));
		when(trading.check(eq(USER), eq(ROLES), any())).thenReturn(approved(10, "1500"))
				.thenThrow(new TradingException(TradingError.NOT_SUPPORTED_BY_BROKER, "Zerodha would refuse it."));
		when(trading.basketMargin(eq(USER), eq("ZERODHA"), any()))
				.thenThrow(new TradingException(TradingError.BROKER_LOGIN_REQUIRED, "Log in to Zerodha."));

		CheckView view = service.check(USER, ROLES, id);

		assertThat(view.items().get(1).errorCode()).isEqualTo("NOT_SUPPORTED_BY_BROKER");
		assertThat(view.combined()).isNull();
		assertThat(view.enough()).isNull();
		assertThat(view.note()).contains("Log in to Zerodha.");
	}

	// ---------------------------------------------------------------- saving

	@Test
	void namesAreUniquePerTraderWhateverTheCase() {
		service.create(USER, new BasketBody("Nifty hedge", "PAPER", List.of()));

		assertThatThrownBy(() -> service.create(USER, new BasketBody("nifty HEDGE", "PAPER", List.of())))
				.hasFieldOrPropertyWithValue("code", "NAME_TAKEN");
	}

	@Test
	void aBasketForABrokerNotSwitchedOnIsRefused() {
		assertThatThrownBy(() -> service.create(USER, new BasketBody("x", "FYERS", List.of())))
				.hasFieldOrPropertyWithValue("code", "BROKER_NOT_AVAILABLE");
	}

	@Test
	void savingKeepsTheItemsGivenByIdAndTheirPlans() {
		long id = basket("PAPER", item("NSE:INFY", Side.LONG, "1500"), item("NSE:TCS", Side.SHORT, "3000"));
		BasketItem first = items(id).get(0);
		first.placed(1, 10L, NOW);

		service.update(USER, id, new BasketBody("Renamed", "PAPER", List.of(
				new ItemEntry(null, item("NSE:ACC", Side.LONG, "2000")),
				new ItemEntry(first.getId(), item("NSE:INFY", Side.LONG, "1510")))));

		List<BasketItem> now = items(id);
		assertThat(now).extracting(i -> i.getRequest().instrument()).containsExactly("NSE:ACC", "NSE:INFY");
		assertThat(now.get(1)).isSameAs(first);
		assertThat(first.getPlanId()).isEqualTo(1L);
		assertThat(first.getRequest().entryPrice()).isEqualByComparingTo("1510");
		assertThatThrownBy(() -> service.update(USER, id, new BasketBody("Renamed", "PAPER",
				List.of(new ItemEntry(999L, item("NSE:ACC", Side.LONG, "2000"))))))
				.hasFieldOrPropertyWithValue("code", "ITEM_NOT_FOUND");
	}

	@Test
	void anotherTradersBasketIsNotFound() {
		assertThatThrownBy(() -> service.place(USER, ROLES, 12345, "run-key-5"))
				.hasFieldOrPropertyWithValue("code", "BASKET_NOT_FOUND");
	}
}
