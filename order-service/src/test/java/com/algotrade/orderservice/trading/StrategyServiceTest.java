package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.algotrade.orderservice.broker.model.BasketMargin;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.port.BrokerAccount;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.config.ExpiryProperties;
import com.algotrade.orderservice.config.IntradayProperties;
import com.algotrade.orderservice.config.MarketHoursProperties;
import com.algotrade.orderservice.config.StrategyProperties;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.contracts.ContractSpecs;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.discipline.Listing;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.discipline.StrategyDecision;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentService;
import com.algotrade.orderservice.killswitch.KillSwitchService;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.settings.SettingsService;
import com.algotrade.orderservice.support.DefaultRules;
import com.algotrade.orderservice.trading.StrategyDtos.LegBody;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyBody;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyList;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyPlaced;

/** A strategy from the API to its legs, on a live broker's prices, funds and margin (all as this test says). */
class StrategyServiceTest {

	private static final long USER = TradingHarness.USER;
	private static final Set<String> ROLES = Set.of("ROLE_TRADER");
	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final String BOUGHT = "NFO:NIFTY24200CE";
	private static final String SOLD = "NFO:NIFTY24000CE";

	private final ScriptedBroker scripted = new ScriptedBroker();
	private final Map<String, String> last = new HashMap<>(Map.of(BOUGHT, "60", SOLD, "150"));
	private final BrokerAccount account = mock(BrokerAccount.class);
	private final KillSwitchService killSwitches = mock(KillSwitchService.class);
	private TradingHarness h;
	private StrategyService strategies;

	@BeforeEach
	void setUp() {
		BrokerPrices prices = mock(BrokerPrices.class);
		h = new TradingHarness(scripted.broker().toBuilder().prices(prices).account(account).build());
		scripted.listener = h.manager;
		when(prices.dayQuotes(anyLong(), any())).thenAnswer(call -> {
			Map<String, DayQuote> quotes = new HashMap<>();
			last.forEach((name, price) -> quotes.put(name, new DayQuote(name, new BigDecimal(price), null, h.clock.instant())));
			return quotes;
		});
		when(account.availableFunds(anyLong(), any())).thenReturn(new BigDecimal("1000000"));
		when(account.basketMargin(anyLong(), any())).thenReturn(Optional.of(new BasketMargin(new BigDecimal("130000"),
				new BigDecimal("40000"), List.of(new BigDecimal("4590"), new BigDecimal("125410")))));

		InstrumentService instruments = mock(InstrumentService.class);
		when(instruments.find(anyString(), anyString(), anyString())).thenAnswer(call -> Optional.ofNullable(listed(call.getArgument(2))));
		when(instruments.listing(anyLong(), anyString(), anyString()))
				.thenReturn(new Listing.Listed("Fake", new BigDecimal("0.05"), 75, LocalDate.parse("2026-12-31")));
		SettingsService settings = mock(SettingsService.class);
		when(settings.resolvedForTrader(anyLong(), any(), any(), anyString())).thenReturn(DefaultRules.forDerivatives());
		ContractSpecs contracts = mock(ContractSpecs.class);
		when(contracts.contract(anyLong(), anyString(), anyString())).thenReturn(Contract.PLAIN);
		PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
		when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());

		BrokerSides sides = new BrokerSides(h.registry);
		TradePlanRepository plans = h.planRepository();
		PlanInputs inputs = new PlanInputs(settings, sides, instruments, new AccountStateService(plans, h.clock), killSwitches);
		PlanViews views = new PlanViews(plans, h.orderRepository(), mock(GttTriggerRepository.class), tx);
		IntradayHours hours = new IntradayHours(new IntradayProperties(null, Duration.ofMinutes(10), Duration.ofMinutes(15)),
				h.registry, new TradingProperties(IST));
		MarketHours market = new MarketHours(MarketHoursProperties.defaults(), new TradingProperties(IST));
		ExpiryHours expiries = new ExpiryHours(ExpiryProperties.defaults(), new TradingProperties(IST));
		PlanService planning = new PlanService(sides, inputs, views, mock(ConversionCheck.class), mock(PaperAccounts.class),
				h.manager, contracts, hours, market, expiries, killSwitches, h.clock, tx);
		StrategyInputs read = new StrategyInputs(sides, inputs, planning, instruments, contracts, expiries,
				StrategyProperties.defaults());
		strategies = new StrategyService(sides, inputs, read, views, h.strategyRepository(), plans, mock(PaperAccounts.class),
				h.manager, hours, market, killSwitches, h.clock, tx);
	}

	/** Zerodha-style list: options on NIFTY, one on BANKNIFTY, one expired, a future. */
	private static InstrumentView listed(String symbol) {
		return switch (symbol) {
			case "NIFTY24200CE" -> contract(symbol, "NIFTY", "CE", "2026-12-31", "24200");
			case "NIFTY24000CE" -> contract(symbol, "NIFTY", "CE", "2026-12-31", "24000");
			case "NIFTYOLD" -> contract(symbol, "NIFTY", "CE", "2026-12-10", "24000");
			case "BANKNIFTY52000CE" -> contract(symbol, "BANKNIFTY", "CE", "2026-12-31", "52000");
			case "NIFTYFUT" -> contract(symbol, "NIFTY", "FUT", "2026-12-31", null);
			default -> null;
		};
	}

	private static InstrumentView contract(String symbol, String underlying, String type, String expiry, String strike) {
		return new InstrumentView("NFO:" + symbol, "NFO", symbol, underlying, type, "NFO-OPT", LocalDate.parse(expiry),
				strike == null ? null : new BigDecimal(strike), new BigDecimal("0.05"), 75);
	}

	@Test
	void aSpreadIsJudgedOnItsMarginTogetherAndTheLimitsItsLegsGoOutWith() {
		var check = live(() -> strategies.check(USER, ROLES, spread(null)));
		StrategyDecision decision = check.decision();

		assertThat(decision.approved()).as(failed(decision).toString()).isTrue();
		assertThat(decision.margin()).isEqualByComparingTo("40000");
		// bought at 61.20 at most, sold at 147 at least: 85.80 received of the 200 between the strikes
		assertThat(check.legs()).extracting(leg -> leg.limitPrice().toPlainString()).containsExactly("61.2", "147");
		assertThat(decision.maxLoss()).isEqualByComparingTo("8565");
		assertThat(decision.premium()).isEqualByComparingTo("6435");
		assertThat(scripted.placed).isEmpty();
	}

	@Test
	void placedItIsOneStrategyWithItsLegsAndTheSameKeyFindsItAgain() {
		StrategyPlaced placed = live(() -> strategies.place(USER, ROLES, spread("strategy-0001")));

		assertThat(placed.decision().approved()).isTrue();
		assertThat(placed.strategy().status()).isEqualTo(StrategyStatus.PLACING);
		assertThat(placed.strategy().underlying()).isEqualTo("NIFTY");
		assertThat(placed.strategy().margin()).isEqualByComparingTo("40000");
		assertThat(placed.strategy().legs()).hasSize(2).allMatch(leg -> leg.strategyId() == placed.strategy().id());
		assertThat(scripted.placed).singleElement().satisfies(order -> assertThat(order.instrument()).isEqualTo(BOUGHT));

		StrategyPlaced again = live(() -> strategies.place(USER, ROLES, spread("strategy-0001")));
		assertThat(again.strategy().id()).isEqualTo(placed.strategy().id());
		assertThat(again.decision()).isNull();
		assertThat(live(() -> strategies.list(USER, StrategyList.OPEN))).hasSize(1);
	}

	@Test
	void aRefusedStrategyPlacesNothingAndSaysWhy() {
		when(account.basketMargin(anyLong(), any())).thenReturn(Optional.of(new BasketMargin(new BigDecimal("950000"),
				new BigDecimal("950000"), List.of(BigDecimal.ONE, BigDecimal.ONE))));

		StrategyPlaced placed = live(() -> strategies.place(USER, ROLES, spread("strategy-0001")));

		assertThat(placed.strategy()).isNull();
		assertThat(failed(placed.decision())).contains("FUNDS");
		assertThat(scripted.placed).isEmpty();
		assertThat(h.strategies).isEmpty();
	}

	@Test
	void withoutABasketMarginASaleCannotBeDecidedButAPurchaseCan() {
		when(account.basketMargin(anyLong(), any())).thenReturn(Optional.empty());

		assertThat(failed(live(() -> strategies.check(USER, ROLES, spread(null))).decision())).containsExactly("FUNDS");
		StrategyDecision bought = live(() -> strategies.check(USER, ROLES, body(null, new LegBody(BOUGHT, Side.LONG, 75))))
				.decision();
		assertThat(bought.approved()).as(failed(bought).toString()).isTrue();
		assertThat(bought.margin()).isEqualByComparingTo("4590");
	}

	@Test
	void aLiveBrokerThatCannotBeReadDecidesNothing() {
		when(account.basketMargin(anyLong(), any())).thenThrow(new BrokerDataException(BrokerDataException.Reason.NOT_LOGGED_IN,
				"Log in to Fake."));

		refused("BROKER_LOGIN_REQUIRED", spread(null));
	}

	@Test
	void itsLegsAreOptionsOfOneUnderlyingEachNamedOnceAndStillTrading() {
		LegBody bought = new LegBody(BOUGHT, Side.LONG, 75);
		refused("INVALID_CHOICES", body(null, bought, new LegBody("NFO:NIFTYFUT", Side.LONG, 75)));
		refused("INVALID_CHOICES", body(null, bought, new LegBody(BOUGHT, Side.SHORT, 75)));
		refused("INVALID_CHOICES", body(null, bought, new LegBody("NFO:BANKNIFTY52000CE", Side.SHORT, 75)));
		refused("CONTRACT_EXPIRED", body(null, new LegBody("NFO:NIFTYOLD", Side.LONG, 75)));
		refused("INSTRUMENT_UNKNOWN", body(null, new LegBody("NFO:NOTHING", Side.LONG, 75)));
	}

	@Test
	void aKillSwitchRefusesItBeforeAnythingIsRead() {
		when(killSwitches.activeReason(USER, ScriptedBroker.CODE)).thenReturn("two losses");

		assertThatThrownBy(() -> live(() -> strategies.place(USER, ROLES, spread("strategy-0001"))))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("KILL_SWITCH"));
	}

	@Test
	void theMarginIsAskedForTheOrdersThatWillGo() {
		List<List<MarginOrder>> asked = new java.util.ArrayList<>();
		when(account.basketMargin(anyLong(), any())).thenAnswer(call -> {
			asked.add(call.getArgument(1));
			return Optional.empty();
		});
		live(() -> strategies.check(USER, ROLES, spread(null)));

		assertThat(asked).singleElement().satisfies(orders -> {
			assertThat(orders).extracting(MarginOrder::side).containsExactly(OrderSide.BUY, OrderSide.SELL);
			assertThat(orders).extracting(MarginOrder::type).containsOnly(OrderType.LIMIT);
			assertThat(orders).extracting(MarginOrder::product).containsOnly(Product.NRML);
		});
	}

	// ---------------------------------------------------------------- helpers

	private static StrategyBody spread(String key) {
		return body(key, new LegBody(BOUGHT, Side.LONG, 75), new LegBody(SOLD, Side.SHORT, 75));
	}

	private static StrategyBody body(String key, LegBody... legs) {
		return new StrategyBody(ScriptedBroker.CODE, "Bear call spread", List.of(legs), null, null, null, key);
	}

	private void refused(String code, StrategyBody body) {
		assertThatThrownBy(() -> live(() -> strategies.check(USER, ROLES, body)))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo(code));
	}

	private static List<String> failed(StrategyDecision decision) {
		return decision.checks().stream().filter(check -> !check.passed()).map(Check::code).toList();
	}

	private static <T> T live(Supplier<T> action) {
		return ModeContext.call(TradingMode.LIVE, action::get);
	}
}
