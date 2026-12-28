package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.BrokerPosition;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.broker.port.BrokerAccount;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.charges.ChargesService;
import com.algotrade.orderservice.config.IntradayProperties;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.contracts.ContractSpecs;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Listing;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.instruments.InstrumentService;
import com.algotrade.orderservice.killswitch.KillSwitchService;
import com.algotrade.orderservice.killswitch.KillSwitchView;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccountService;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.paper.PaperBroker;
import com.algotrade.orderservice.paper.PaperExchange;
import com.algotrade.orderservice.paper.PaperPeriods;
import com.algotrade.orderservice.paper.PaperPriceBook;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.paper.PaperProperties;
import com.algotrade.orderservice.settings.SettingsService;
import com.algotrade.orderservice.support.DefaultRules;
import com.algotrade.orderservice.trading.TradingDtos.BrokerChoices;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;
import com.algotrade.orderservice.trading.TradingDtos.StatusView;
import com.algotrade.orderservice.zerodha.ZerodhaBroker;
import com.algotrade.orderservice.zerodha.ZerodhaProperties;

/**
 * A ZERODHA plan judged on Zerodha's price and funds, with the real rules, account state and
 * engine; only the broker's data is a stand-in.
 */
class TradingLiveTest {

	static final long USER = 7;
	static final Set<String> ROLES = Set.of("ROLE_TRADER");
	static final Instant NOW = Instant.parse("2026-12-18T05:00:00Z");

	final Clock clock = Clock.fixed(NOW, ZoneId.of("Asia/Kolkata"));
	final List<String> calls = new ArrayList<>();
	final List<TradePlan> recent = new ArrayList<>();
	final PaperPriceBook paperPrices = new PaperPriceBook(clock);
	PaperExchange paper;
	final OrderManager manager = mock(OrderManager.class);
	final TradePlanRepository plans = mock(TradePlanRepository.class);
	final BrokerOrderRepository orders = mock(BrokerOrderRepository.class);
	final OrderEventRepository events = mock(OrderEventRepository.class);

	/** What Zerodha says, or why it cannot. */
	BigDecimal zerodhaPrice = new BigDecimal("1500");
	BigDecimal zerodhaFunds = new BigDecimal("500000");
	BrokerDataException zerodhaFails;
	/** Zerodha's margin for the order asked (null: it gives none); {@link #zerodhaMarginFails}: it cannot be read. */
	BigDecimal zerodhaMargin;
	BrokerDataException zerodhaMarginFails;
	com.algotrade.orderservice.broker.model.MarginOrder marginAsked;
	List<com.algotrade.orderservice.broker.model.BrokerPosition> zerodhaPositions = List.of();
	Decision submitted;

	BrokerSides sides;
	PlanService planning;
	PortfolioService portfolio;
	StatusService statusService;
	PaperAccountService paperAccount;
	MarginCalculator margins;
	final com.algotrade.orderservice.charges.MtfRates mtf = mock(com.algotrade.orderservice.charges.MtfRates.class);
	KillSwitchService killSwitches;
	final InstrumentService instruments = mock(InstrumentService.class);
	/** What Zerodha's instrument list says about NSE:INFY. */
	Listing infy = new Listing.Listed("Zerodha", new BigDecimal("0.05"), 1, null);
	SettingsService settings;

	@BeforeEach
	void setUp() {
		PaperAccount account = BeanUtils.instantiateClass(PaperAccount.class);
		ReflectionTestUtils.setField(account, "userId", USER);
		account.reset(new BigDecimal("1000000"), NOW);
		PaperAccounts accounts = mock(PaperAccounts.class);
		when(accounts.locked(anyLong())).thenAnswer(call -> {
			calls.add("lock");
			return account;
		});

		settings = mock(SettingsService.class);
		when(settings.resolvedForTrader(anyLong(), any(), any(), anyString())).thenReturn(DefaultRules.VALUES);
		when(plans.recentAndActive(eq(USER), any(), any())).thenReturn(recent);
		killSwitches = mock(KillSwitchService.class);
		when(killSwitches.view(anyLong(), anyString()))
				.thenReturn(new KillSwitchView("ALL", false, null, null, null, false, null, false, List.of()));

		PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
		when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());

		BrokerPrices zerodhaPrices = new BrokerPrices() {
			@Override
			public Optional<Quote> quote(long userId, String instrument) {
				calls.add("quote");
				if (zerodhaFails != null) {
					throw zerodhaFails;
				}
				return Optional.ofNullable(zerodhaPrice).map(p -> new Quote(instrument, p, NOW));
			}

			@Override
			public Map<String, com.algotrade.orderservice.broker.model.DayQuote> dayQuotes(long userId,
					java.util.Collection<String> instruments) {
				if (zerodhaFails != null) {
					throw zerodhaFails;
				}
				return Map.of("NSE:INFY", new com.algotrade.orderservice.broker.model.DayQuote("NSE:INFY", zerodhaPrice,
						null, NOW));
			}
		};
		BrokerAccount zerodhaAccount = new BrokerAccount() {
			@Override
			public BigDecimal availableFunds(long userId, String instrument) {
				calls.add("funds");
				if (zerodhaFails != null) {
					throw zerodhaFails;
				}
				return zerodhaFunds;
			}

			@Override
			public List<com.algotrade.orderservice.broker.model.BrokerPosition> positions(long userId) {
				if (zerodhaFails != null) {
					throw zerodhaFails;
				}
				return zerodhaPositions;
			}

			@Override
			public List<com.algotrade.orderservice.broker.model.BrokerHolding> holdings(long userId) {
				return List.of();
			}

			@Override
			public Optional<BigDecimal> requiredMargin(long userId,
					com.algotrade.orderservice.broker.model.MarginOrder order) {
				calls.add("margin");
				marginAsked = order;
				if (zerodhaFails != null) {
					throw zerodhaFails;
				}
				if (zerodhaMarginFails != null) {
					throw zerodhaMarginFails;
				}
				return Optional.ofNullable(zerodhaMargin);
			}

			@Override
			public Optional<com.algotrade.orderservice.broker.model.BasketMargin> basketMargin(long userId,
					List<com.algotrade.orderservice.broker.model.MarginOrder> orders) {
				return Optional.empty();
			}
		};

		when(manager.submit(anyLong(), any(), any(), any(), any())).thenAnswer(call -> {
			// As the order manager does: the user's lock first; the paper account only for a paper plan.
			calls.add("lock");
			Function<PaperAccount, Decision> decider = call.getArgument(4);
			facts = call.getArgument(3);
			PlanRequest asked = call.getArgument(1);
			submitted = decider.apply("PAPER".equals(asked.brokerCode()) ? accounts.locked(USER) : null);
			TradePlan plan = TradePlan.decided(USER, call.getArgument(1), submitted, call.getArgument(2), NOW);
			ReflectionTestUtils.setField(plan, "id", 1L);
			when(plans.findByIdAndUserId(1L, USER)).thenReturn(Optional.of(plan));
			return 1L;
		});

		// The brokers as they are: Paper's profile, and Zerodha's profile and rules (it is never asked to send
		// here), with Zerodha's prices and account as this test says.
		paper = mock(PaperExchange.class);
		PaperProperties paperProperties = new PaperProperties(new BigDecimal("1000000"), null, null);
		PaperPrices paperFeed = new PaperPrices(code -> Optional.empty(), paperPrices, paperProperties, clock);
		Broker zerodhaBroker = new ZerodhaBroker(new ZerodhaProperties(true, URI.create("http://127.0.0.1:9"), "CNC",
				"-1", Duration.ofSeconds(1), Duration.ofSeconds(1)), userId -> Optional.empty(), zerodhaPrices, clock)
				.broker().toBuilder().account(zerodhaAccount).build();
		BrokerRegistry brokers = new BrokerRegistry(List.of(PaperBroker.create(paperProperties, paper, paperFeed,
				new com.algotrade.orderservice.paper.PaperMargins(code -> Optional.empty(), paperProperties), accounts,
				new TransactionTemplate(tx)), zerodhaBroker));

		sides = new BrokerSides(brokers);
		IntradayHours hours = new IntradayHours(new com.algotrade.orderservice.config.IntradayProperties(null,
				Duration.ofMinutes(10), Duration.ofMinutes(15)), brokers,
				new com.algotrade.orderservice.config.TradingProperties(ZoneId.of("Asia/Kolkata")));
		PlanInputs inputs = new PlanInputs(settings, sides, instruments, new AccountStateService(plans, clock), killSwitches);
		GttTriggerRepository gtts = mock(GttTriggerRepository.class);
		PlanViews views = new PlanViews(plans, orders, gtts, tx);
		ConversionCheck conversions = new ConversionCheck(brokers, hours, clock);
		ContractSpecs contracts = mock(ContractSpecs.class);
		when(contracts.contract(anyLong(), anyString(), anyString())).thenReturn(com.algotrade.orderservice.discipline.Contract.PLAIN);
		planning = new PlanService(sides, inputs, views, conversions, accounts, manager, contracts, hours,
				new MarketHours(com.algotrade.orderservice.config.MarketHoursProperties.defaults(), new TradingProperties(ZoneId.of("Asia/Kolkata"))),
				new ExpiryHours(com.algotrade.orderservice.config.ExpiryProperties.defaults(), new TradingProperties(ZoneId.of("Asia/Kolkata"))),
				killSwitches, clock, tx);
		portfolio = new PortfolioService(sides, views, conversions, plans, orders, gtts, events,
				mock(com.algotrade.orderservice.charges.ChargesService.class), clock);
		statusService = new StatusService(sides, inputs, accounts, killSwitches, settings, manager, clock, tx);
		margins = new MarginCalculator(sides, inputs, accounts, contracts, mtf, clock, tx);
		paperAccount = new PaperAccountService(mock(AccountLocks.class), accounts, plans,
				mock(com.algotrade.orderservice.paper.PaperPeriods.class), paperFeed, paper, clock);
		when(instruments.listing(anyLong(), anyString(), anyString())).thenAnswer(call -> infy);
	}

	/** What the plan was submitted with: the price it was judged at, its tick, its contract (none for shares). */
	PlanFacts facts;

	static PlanRequest zerodhaPlan(Integer quantity) {
		return new PlanRequest("ZERODHA", "NSE:INFY", Side.LONG, EntryType.MARKET, null, new BigDecimal("1490"),
				new BigDecimal("1530"), quantity);
	}

	static List<String> failed(Decision decision) {
		return decision.failures().stream().map(Check::code).toList();
	}

	// ---------------------------------------------------------------- paper and live kept apart

	/** Where the manager was asked to cancel waiting entries: "side broker" (broker null: all there). */
	List<String> cancelsAsked() {
		List<String> asked = new ArrayList<>();
		when(manager.cancelWaitingEntries(anyLong(), any(), anyString())).thenAnswer(call -> {
			asked.add(ModeContext.require() + " " + call.getArgument(0) + " " + call.getArgument(1));
			return 0;
		});
		return asked;
	}

	@Test
	void anAccountsKillSwitchCancelsWaitingEntriesOnThatAccountOnly() {
		List<String> asked = cancelsAsked();

		statusService.engageKillSwitch(USER, "zerodha", "two losses");
		assertThat(asked).containsExactly("LIVE 7 ZERODHA");
		org.mockito.Mockito.verify(killSwitches).engage(USER, "ZERODHA", "two losses", USER);

		asked.clear();
		statusService.engageKillSwitch(USER, "PAPER", null);
		assertThat(asked).containsExactly("PAPER 7 PAPER");
	}

	@Test
	void withAKillSwitchOnAPlanIsRefusedBeforeAnyLockOrBrokerCall() {
		when(killSwitches.activeReason(USER, "ZERODHA")).thenReturn("two losses");

		assertThatThrownBy(() -> ModeContext.call(TradingMode.LIVE,
				() -> planning.submit(USER, ROLES, zerodhaPlan(null), "ticket-0201")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("KILL_SWITCH"))
				.hasMessageContaining("two losses");
		assertThat(calls).isEmpty();
	}

	@Test
	void withAKillSwitchOnARepeatedRequestStillGetsItsFirstPlan() {
		PlanView first = ModeContext.call(TradingMode.LIVE,
				() -> planning.submit(USER, ROLES, zerodhaPlan(null), "ticket-0202"));
		Optional<TradePlan> stored = plans.findByIdAndUserId(first.id(), USER);
		when(plans.findByUserIdAndClientKey(USER, "ticket-0202")).thenReturn(stored);
		when(killSwitches.activeReason(USER, "ZERODHA")).thenReturn("two losses");
		calls.clear();

		PlanView again = ModeContext.call(TradingMode.LIVE,
				() -> planning.submit(USER, ROLES, zerodhaPlan(null), "ticket-0202"));

		assertThat(again.id()).isEqualTo(first.id());
		assertThat(calls).isEmpty();
	}

	@Test
	void stopEverythingCancelsOnBothSides() {
		List<String> asked = cancelsAsked();

		statusService.engageKillSwitch(USER, null, null);

		assertThat(asked).containsExactly("PAPER 7 null", "LIVE 7 null");
		org.mockito.Mockito.verify(killSwitches).engage(USER, "ALL", null, USER);
	}

	@Test
	void aTypedPaperPriceIsRefusedWhileTheLiveFeedGivesOne() {
		paperPrices.live(USER, "NSE:INFY", new BigDecimal("1500"), null, "ZERODHA", NOW.minusSeconds(5));

		assertThatThrownBy(() -> paperAccount.updatePrices(USER, List.of(new TradingDtos.PriceItem("nse:infy",
				new BigDecimal("1400"))))).isInstanceOfSatisfying(TradingException.class,
						e -> assertThat(e.getCode()).isEqualTo("LIVE_PRICE"));
		assertThat(paperPrices.price(USER, "NSE:INFY")).get().extracting(p -> p.source()).isEqualTo("ZERODHA");

		// another trader with no live price may type theirs; it is marked and moves only their paper
		assertThat(paperAccount.updatePrices(8, List.of(new TradingDtos.PriceItem("NSE:INFY", new BigDecimal("1400")))))
				.extracting(p -> p.source()).containsExactly("TYPED");
		org.mockito.Mockito.verify(paper).onPrice(8L, "NSE:INFY", new BigDecimal("1400"));
		assertThat(paperAccount.prices(USER)).extracting(p -> p.lastPrice()).containsExactly(new BigDecimal("1500"));
	}

	@Test
	void eachPlanIsJudgedOnItsOwnSidesRules() {
		planning.check(USER, ROLES, zerodhaPlan(null));
		paperPrices.typed(USER, "NSE:INFY", new BigDecimal("1000"));
		planning.check(USER, ROLES, new PlanRequest("PAPER", "NSE:INFY", Side.LONG, EntryType.MARKET, null,
				new BigDecimal("990"), new BigDecimal("1030"), null));

		org.mockito.Mockito.verify(settings).resolvedForTrader(USER, ROLES, TradingMode.LIVE, "ZERODHA");
		org.mockito.Mockito.verify(settings).resolvedForTrader(USER, ROLES, TradingMode.PAPER, "PAPER");
	}

	@Test
	void aKillSwitchForNoAccountHereIsRefused() {
		assertThatThrownBy(() -> statusService.engageKillSwitch(USER, "FYERS", null))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("UNKNOWN_SCOPE"));
	}

	@Test
	void withPreCommitmentOnlyPapersReleaseIsImmediate() {
		when(settings.precommitted(anyLong(), any())).thenReturn(true);

		statusService.releaseKillSwitch(USER, ROLES, "PAPER");
		statusService.releaseKillSwitch(USER, ROLES, "ZERODHA");
		statusService.releaseKillSwitch(USER, ROLES, null);

		org.mockito.Mockito.verify(killSwitches).release(USER, "PAPER", USER, true);
		org.mockito.Mockito.verify(killSwitches).release(USER, "ZERODHA", USER, false);
		org.mockito.Mockito.verify(killSwitches).release(USER, "ALL", USER, false);
	}

	@Test
	void thePlatformSwitchCancelsEveryonesWaitingEntriesOnBothSides() {
		List<String> asked = cancelsAsked();
		when(manager.traders())
				.thenAnswer(call -> ModeContext.require() == TradingMode.PAPER ? List.of(7L) : List.of(8L, 9L));
		when(killSwitches.view(anyLong(), anyString()))
				.thenReturn(new KillSwitchView("ALL", true, "outage", NOW, null, true, "outage", true, List.of("ALL")));

		KillSwitchView view = statusService.engagePlatformKillSwitch(1, "outage");

		assertThat(asked).containsExactly("PAPER 7 null", "LIVE 8 null", "LIVE 9 null");
		assertThat(view.platformOn()).isTrue();
		org.mockito.Mockito.verify(killSwitches).engage(0L, "ALL", "outage", 1L);
	}

	@Test
	void onEachSideOnlyItsOwnBrokersAreOffered() {
		assertThat(ModeContext.call(TradingMode.PAPER, sides::codes)).containsExactly("PAPER");
		assertThat(ModeContext.call(TradingMode.LIVE, sides::codes)).containsExactly("ZERODHA");
	}

	@Test
	void onPaperALivePlanIsRefusedBeforeZerodhaIsAsked() {
		assertThatThrownBy(() -> ModeContext.call(TradingMode.PAPER, () -> planning.check(USER, ROLES, zerodhaPlan(null))))
				.isInstanceOfSatisfying(TradingException.class, e -> {
					assertThat(e.getCode()).isEqualTo("MODE_MISMATCH");
					assertThat(e.getStatus().value()).isEqualTo(409);
				});
		assertThatThrownBy(() -> ModeContext.call(TradingMode.PAPER,
				() -> planning.submit(USER, ROLES, zerodhaPlan(null), "ticket-0002")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("MODE_MISMATCH"));
		assertThat(calls).isEmpty();
	}

	@Test
	void inLiveAPaperPlanIsRefused() {
		PlanRequest paper = new PlanRequest("PAPER", "NSE:INFY", Side.LONG, EntryType.MARKET, null,
				new BigDecimal("990"), new BigDecimal("1030"), null);

		assertThatThrownBy(() -> ModeContext.call(TradingMode.LIVE, () -> planning.check(USER, ROLES, paper)))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("MODE_MISMATCH"));
		assertThatThrownBy(() -> ModeContext.call(TradingMode.LIVE, () -> statusService.status(USER, ROLES, "PAPER")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("MODE_MISMATCH"));
	}

	@Test
	void theStatusWithNoBrokerNamedIsTheSidesOwn() {
		StatusView live = ModeContext.call(TradingMode.LIVE, () -> statusService.status(USER, ROLES, null));
		assertThat(live.account().cash()).isEqualByComparingTo("500000");
		assertThat(calls).containsExactly("funds");

		StatusView paper = ModeContext.call(TradingMode.PAPER, () -> statusService.status(USER, ROLES, null));
		assertThat(paper.account().startingCapital()).isEqualByComparingTo("1000000");
	}

	@Test
	void aLivePlanIsDecidedWithoutThePaperAccount() {
		ModeContext.call(TradingMode.LIVE, () -> planning.submit(USER, ROLES, zerodhaPlan(null), "ticket-0003"));

		assertThat(submitted.approved()).isTrue();
		assertThat(calls).containsExactly("quote", "funds", "margin", "lock"); // the manager's lock; no paper account
	}

	// ---------------------------------------------------------------- futures and options at expiry

	static com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView option(String symbol, String expiry) {
		return new com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView("NFO:" + symbol, "NFO", symbol,
				"NIFTY", "CE", "NFO-OPT", java.time.LocalDate.parse(expiry), new BigDecimal("24100"), new BigDecimal("0.05"), 1,
				"CASH", "NSE:NIFTY 50", null, null, null, null, null);
	}

	static PlanRequest optionPlan(String instrument) {
		return new PlanRequest("ZERODHA", instrument, Side.LONG, EntryType.MARKET, null, new BigDecimal("1490"),
				new BigDecimal("1530"), 1);
	}

	@Test
	void aFutureOrOptionPlanKeepsItsInstrumentSnapshot() {
		when(instruments.find("ZERODHA", "NFO", "NIFTY26D2424100CE")).thenReturn(Optional.of(option("NIFTY26D2424100CE",
				"2026-12-24")));

		ModeContext.call(TradingMode.LIVE, () -> planning.submit(USER, ROLES, optionPlan("NFO:NIFTY26D2424100CE"),
				"ticket-0101"));

		assertThat(facts.snapshot()).isEqualTo(new InstrumentSnapshot("ZERODHA", NOW, "NIFTY", "CE",
				java.time.LocalDate.parse("2026-12-24"), new BigDecimal("24100"), 1, SettlementType.CASH, "NSE:NIFTY 50"));
	}

	@Test
	void aFutureOrOptionNotOnTheListTakesNoPlan() {
		// the list here does not have it: without a snapshot it could not be settled at expiry
		assertThatThrownBy(() -> planning.check(USER, ROLES, optionPlan("NFO:NIFTY26D2424100CE")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("INSTRUMENT_UNKNOWN"));
		assertThatThrownBy(() -> ModeContext.call(TradingMode.LIVE,
				() -> planning.submit(USER, ROLES, optionPlan("NFO:NIFTY26D2424100CE"), "ticket-0102")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("INSTRUMENT_UNKNOWN"));

		assertThat(calls).isEmpty(); // refused before Zerodha is asked anything
		org.mockito.Mockito.verify(manager, org.mockito.Mockito.never()).submit(anyLong(), any(), any(), any(), any());
	}

	@Test
	void sharesNeedNoSnapshot() {
		ModeContext.call(TradingMode.LIVE, () -> planning.submit(USER, ROLES, zerodhaPlan(null), "ticket-0103"));

		assertThat(facts.snapshot()).isNull();
	}

	@Test
	void theMarginCalculatorGivesEachProductItsMarginAndTheMostTheLimitsAllow() {
		zerodhaMargin = new BigDecimal("3000"); // for 10 at ₹1,500: ₹300 a share, 5x
		when(mtf.interest(eq("ZERODHA"), eq("NSE"), any(), any())).thenReturn(Optional.of(
				new com.algotrade.orderservice.charges.MtfRates.Cost(new BigDecimal("4.80"), BigDecimal.ZERO, List.of())));

		MarginTable bought = ModeContext.call(TradingMode.LIVE,
				() -> margins.table(USER, ROLES, null, "NSE:INFY", Side.LONG, 10, null));

		assertThat(bought.brokerCode()).isEqualTo("ZERODHA");
		assertThat(bought.price()).isEqualByComparingTo("1500");
		assertThat(bought.value()).isEqualByComparingTo("15000");
		assertThat(bought.availableMargin()).isEqualByComparingTo("400000"); // 80% of ₹5,00,000
		assertThat(bought.products()).extracting(MarginTable.ProductMargin::product)
				.containsExactlyInAnyOrder(Product.CNC, Product.MIS, Product.MTF);
		assertThat(bought.products()).allSatisfy(p -> {
			assertThat(p.margin()).isEqualByComparingTo("3000");
			assertThat(p.leverage()).isEqualByComparingTo("5");
			assertThat(p.maxQuantity()).isEqualTo(53); // the position size, ₹80,000 of shares whatever the margin
			assertThat(p.borrowed() != null).isEqualTo(p.product() == Product.MTF);
		});
		MarginTable.ProductMargin mtfRow = bought.products().stream().filter(p -> p.product() == Product.MTF).findFirst().orElseThrow();
		assertThat(mtfRow.borrowed()).isEqualByComparingTo("12000");
		assertThat(mtfRow.interestPerDay()).isEqualByComparingTo("4.80");

		MarginTable sold = ModeContext.call(TradingMode.LIVE,
				() -> margins.table(USER, ROLES, "ZERODHA", "NSE:INFY", Side.SHORT, null, new BigDecimal("1400")));
		assertThat(sold.quantity()).isEqualTo(1);
		assertThat(sold.products()).extracting(MarginTable.ProductMargin::product).containsExactly(Product.MIS);
	}

	@Test
	void theMarginCalculatorNeedsAPrice() {
		zerodhaPrice = null;

		assertThatThrownBy(() -> ModeContext.call(TradingMode.LIVE,
				() -> margins.table(USER, ROLES, null, "NSE:INFY", Side.LONG, 10, null)))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("NO_PRICE"));
	}

	@Test
	void aContractThatHasStoppedTradingTakesNoPlanAndNoExit() {
		when(instruments.find("ZERODHA", "NFO", "NIFTY26D1724100CE")).thenReturn(Optional.of(option("NIFTY26D1724100CE",
				"2026-12-17")));

		assertThatThrownBy(() -> planning.check(USER, ROLES, optionPlan("NFO:NIFTY26D1724100CE")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("CONTRACT_EXPIRED"));
		assertThat(calls).isEmpty(); // refused before Zerodha is asked anything

		TradePlan open = TradePlan.decided(USER, optionPlan("NFO:NIFTY26D1724100CE"),
				new Decision(true, 1, new BigDecimal("1500"), BigDecimal.TEN, List.of()), NOW.minus(Duration.ofDays(2)));
		ReflectionTestUtils.setField(open, "id", 9L);
		open.entryFilled(new BigDecimal("1500"), NOW.minus(Duration.ofDays(2)));
		open.keep(new PlanFacts(null, null, new InstrumentSnapshot("ZERODHA", NOW.minus(Duration.ofDays(2)), "NIFTY", "CE",
				java.time.LocalDate.parse("2026-12-17"), new BigDecimal("24100"), 1, SettlementType.CASH, "NSE:NIFTY 50"),
				null, null));
		when(plans.findByIdAndUserId(9L, USER)).thenReturn(Optional.of(open));

		assertThatThrownBy(() -> planning.exit(USER, 9L)).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("CONTRACT_EXPIRED"));
		org.mockito.Mockito.verify(manager, org.mockito.Mockito.never()).exit(anyLong(), anyLong());
	}

	@Test
	void theBrokersOnOfferArePaperThenTheLiveOnesSwitchedOn() {
		assertThat(sides.codes()).containsExactly("PAPER", "ZERODHA");
	}

	@Test
	void aZerodhaPlanIsJudgedOnZerodhasPriceAndFunds() {
		paperPrices.typed(USER, "NSE:INFY", new BigDecimal("900")); // the paper price must not be used

		Decision decision = planning.check(USER, ROLES, zerodhaPlan(null));

		assertThat(decision.approved()).as(decision.failures().toString()).isTrue();
		assertThat(decision.entryPrice()).isEqualByComparingTo("1500");
		// ₹5,00,000 at Zerodha: 80% deployable is ₹4,00,000; the largest position (20%) is ₹80,000 = 53 at ₹1,500.
		assertThat(decision.quantity()).isEqualTo(53);
	}

	@Test
	void notEnoughFundsAtZerodhaIsRefused() {
		zerodhaFunds = new BigDecimal("50000");

		Decision decision = planning.check(USER, ROLES, zerodhaPlan(40)); // ₹60,000

		assertThat(decision.approved()).isFalse();
		assertThat(failed(decision)).contains("FUNDS");
	}

	@Test
	void theFundsCheckCountsZerodhasMarginAndThePlanSetsThatAside() {
		zerodhaMargin = new BigDecimal("3000"); // MIS: a fifth of 10 x ₹1,500

		Decision decision = planning.check(USER, ROLES, zerodhaPlan(10));

		assertThat(decision.approved()).as(decision.failures().toString()).isTrue();
		assertThat(decision.blockedAmount()).isEqualByComparingTo("3000");
		assertThat(decision.checks()).filteredOn(c -> c.code().equals("FUNDS")).singleElement()
				.satisfies(c -> assertThat(c.message()).contains("Required margin ₹3000.00 (Zerodha's margin)"));
		assertThat(marginAsked.quantity()).isEqualTo(10);
		assertThat(marginAsked.side()).isEqualTo(OrderSide.BUY);
		assertThat(marginAsked.type()).isEqualTo(OrderType.MARKET);
	}

	@Test
	void sizedByTheEngineTheMarginOfOneLotPricesEachUnit() {
		zerodhaMargin = new BigDecimal("300"); // one share: ₹300 (MIS)

		Decision decision = planning.check(USER, ROLES, zerodhaPlan(null));

		assertThat(marginAsked.quantity()).isEqualTo(1); // NSE: a lot of 1
		assertThat(decision.quantity()).isPositive();
		assertThat(decision.blockedAmount()).isEqualByComparingTo(new BigDecimal("300").multiply(BigDecimal.valueOf(decision.quantity())));
	}

	@Test
	void freeFundsBelowTheMarginAreRefused() {
		zerodhaFunds = new BigDecimal("50000");
		zerodhaMargin = new BigDecimal("1200000"); // an order Zerodha prices far above its value

		assertThat(failed(planning.check(USER, ROLES, zerodhaPlan(2)))).contains("FUNDS");
	}

	@Test
	void aMarginZerodhaCannotGiveRefusesTheLivePlan() {
		zerodhaMarginFails = new BrokerDataException(Reason.UNAVAILABLE, "Zerodha's order margin could not be read.");

		assertThatThrownBy(() -> planning.check(USER, ROLES, zerodhaPlan(10))).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("BROKER_DATA_UNAVAILABLE"));
	}

	@Test
	void anOptionSoldWithoutZerodhasMarginIsNotDecidedOnItsValue() {
		zerodhaMargin = null; // Zerodha gives no margin: the premium would understate it
		when(instruments.find("ZERODHA", "NFO", "NIFTY26D3124100CE")).thenReturn(Optional.of(option("NIFTY26D3124100CE",
				"2026-12-31")));

		Decision decision = planning.check(USER, ROLES, new PlanRequest("ZERODHA", "NFO:NIFTY26D3124100CE", Side.SHORT,
				EntryType.MARKET, null, new BigDecimal("1510"), new BigDecimal("1480"), 1));

		assertThat(failed(decision)).contains("FUNDS");
		assertThat(decision.checks()).filteredOn(c -> c.code().equals("FUNDS")).singleElement()
				.satisfies(c -> assertThat(c.message()).startsWith("Selling an option needs the broker's margin"));
	}

	@Test
	void anInstrumentZerodhaHasNoPriceForIsRefused() {
		zerodhaPrice = null;

		assertThat(failed(planning.check(USER, ROLES, zerodhaPlan(null)))).contains("PRICE_AVAILABLE");
	}

	@Test
	void zerodhaIsAskedBeforeTheLockAndNeverInsideIt() {
		planning.submit(USER, ROLES, zerodhaPlan(null), "ticket-0001");

		assertThat(calls).containsExactly("quote", "funds", "margin", "lock");
		assertThat(submitted.approved()).isTrue();
	}

	@Test
	void withoutAZerodhaLoginNothingIsDecided() {
		zerodhaFails = new BrokerDataException(Reason.NOT_LOGGED_IN, "Not logged in to Zerodha today: log in first.");

		assertThatThrownBy(() -> planning.check(USER, ROLES, zerodhaPlan(null))).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("BROKER_LOGIN_REQUIRED"));
		assertThatThrownBy(() -> planning.submit(USER, ROLES, zerodhaPlan(null), null)).isInstanceOf(TradingException.class);
		assertThat(calls).doesNotContain("lock");
	}

	@Test
	void zerodhaNotAnsweringIsUnavailable() {
		zerodhaFails = new BrokerDataException(Reason.UNAVAILABLE, "Zerodha did not answer for the price of NSE:INFY.");

		assertThatThrownBy(() -> planning.check(USER, ROLES, zerodhaPlan(null))).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("BROKER_DATA_UNAVAILABLE"));
	}

	@Test
	void aBrokerThatIsNotSwitchedOnIsRefused() {
		PlanRequest fyers = new PlanRequest("FYERS", "NSE:INFY", Side.LONG, EntryType.MARKET, null,
				new BigDecimal("1490"), new BigDecimal("1530"), null);

		assertThatThrownBy(() -> planning.check(USER, ROLES, fyers)).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("BROKER_NOT_AVAILABLE"));
	}

	@Test
	void withoutRulesSetForTheRoleNothingIsDecided() {
		Map<String, String> partial = new java.util.HashMap<>(DefaultRules.VALUES);
		partial.put("risk.perTrade.percent", null);
		when(settings.resolvedForTrader(anyLong(), any(), any(), anyString())).thenReturn(partial);
		when(settings.labels(any())).thenReturn(List.of("Risk per trade"));

		assertThatThrownBy(() -> planning.check(USER, ROLES, zerodhaPlan(null))).isInstanceOfSatisfying(
				TradingException.class, e -> {
					assertThat(e.getCode()).isEqualTo("RULES_NOT_SET");
					assertThat(e.getMessage()).contains("Risk per trade");
				});
		assertThat(calls).isEmpty(); // Zerodha is not even asked
	}

	@Test
	void paperPlansStillUseThePaperBook() {
		paperPrices.typed(USER, "NSE:INFY", new BigDecimal("1000"));
		PlanRequest paper = new PlanRequest("PAPER", "NSE:INFY", Side.LONG, EntryType.MARKET, null,
				new BigDecimal("990"), new BigDecimal("1030"), null);

		Decision decision = planning.check(USER, ROLES, paper);

		assertThat(decision.entryPrice()).isEqualByComparingTo("1000");
		assertThat(calls).doesNotContain("quote", "funds");
	}

	@Test
	void theStatusShowsZerodhasFunds() {
		StatusView status = statusService.status(USER, ROLES, "zerodha");

		assertThat(status.account().startingCapital()).isNull();
		assertThat(status.account().cash()).isEqualByComparingTo("500000");
		assertThat(status.discipline().deployableCapital()).isEqualByComparingTo("400000");
		assertThat(calls).containsExactly("funds"); // live: the paper account is neither read nor locked
	}

	// ---------------------------------------------------------------- product, variety, validity

	static PlanRequest choosing(String broker, String instrument, Integer quantity, EntryChoices choices) {
		return new PlanRequest(broker, instrument, Side.LONG, EntryType.MARKET, null, new BigDecimal("1490"),
				new BigDecimal("1530"), quantity, choices);
	}

	static String refusalCode(Runnable call) {
		try {
			call.run();
		} catch (TradingException e) {
			return e.getCode();
		}
		throw new AssertionError("not refused");
	}

	static PlanRequest gttPlan(String broker, EntryType type, Product product, Validity validity) {
		return new PlanRequest(broker, "NSE:INFY", Side.LONG, type, type == EntryType.LIMIT ? new BigDecimal("1400") : null,
				new BigDecimal("1380"), new BigDecimal("1460"), null,
				new EntryChoices(product, Variety.GTT, validity, validity == Validity.TTL ? 5 : null, null));
	}

	// ---------------------------------------------------------------- the order book

	@Test
	void theOrderBookIsTodaysOrdersAndOlderLiveOnesWithTheirPlans() {
		PlanRequest request = new PlanRequest("ZERODHA", "NSE:INFY", Side.LONG, EntryType.MARKET, null,
				new BigDecimal("1490"), new BigDecimal("1530"), 10);
		TradePlan plan = TradePlan.decided(USER, request, new Decision(true, 10, new BigDecimal("1500"),
				new BigDecimal("100"), List.of()), NOW);
		ReflectionTestUtils.setField(plan, "id", 3L);
		BrokerOrder entry = BrokerOrder.pending(plan, OrderRole.ENTRY, OrderSide.BUY, OrderType.MARKET, plan.getQuantity(), null, null,
				plan.entryOptions(), NOW);
		ReflectionTestUtils.setField(entry, "id", 11L);
		entry.moveTo(OrderStatus.OPEN, null, null, null, NOW);
		entry.moveTo(OrderStatus.FILLED, new BigDecimal("1500.5"), "COMPLETE", null, NOW);
		BrokerOrder stop = BrokerOrder.pending(plan, OrderRole.STOP, OrderSide.SELL, OrderType.SL_M, plan.getQuantity(), null,
				new BigDecimal("1490"), plan.closingOptions(), NOW);
		ReflectionTestUtils.setField(stop, "id", 12L);
		// Midnight in the trading zone (IST), as an instant: 18:30 UTC the day before.
		when(orders.book(eq(USER), eq(Instant.parse("2026-12-17T18:30:00Z")), any(), any()))
				.thenReturn(List.of(stop, entry));
		when(plans.findAllById(any())).thenReturn(List.of(plan));

		List<TradingDtos.BookOrder> book = portfolio.orders(USER);

		assertThat(book).extracting(TradingDtos.BookOrder::id).containsExactly(12L, 11L);
		TradingDtos.BookOrder filled = book.get(1);
		assertThat(filled.filledQuantity()).isEqualTo(10);
		assertThat(filled.averagePrice()).isEqualByComparingTo("1500.5");
		assertThat(filled.planId()).isEqualTo(3L);
		assertThat(filled.planStatus()).isEqualTo(PlanStatus.PENDING_ENTRY);
		assertThat(filled.viaGtt()).isFalse();
		assertThat(book.getFirst().filledQuantity()).isZero();
		assertThat(book.getFirst().triggerPrice()).isEqualByComparingTo("1490");
	}

	@Test
	void anOrderOfSomeoneElseHasNoJournalHere() {
		when(orders.findByIdAndUserId(11L, USER)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> portfolio.orderEvents(USER, 11L)).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("ORDER_NOT_FOUND"));
	}

	@Test
	void aGttEntryIsALimitHeldOvernightAtABrokerWithGtts() {
		assertThat(refusalCode(() -> planning.resolve(gttPlan("PAPER", EntryType.LIMIT, Product.CNC, Validity.DAY))))
				.isEqualTo("NOT_SUPPORTED_BY_BROKER");
		assertThat(refusalCode(() -> planning.resolve(gttPlan("ZERODHA", EntryType.MARKET, Product.CNC, Validity.DAY))))
				.isEqualTo("GTT_NEEDS_LIMIT");
		assertThat(refusalCode(() -> planning.resolve(gttPlan("ZERODHA", EntryType.LIMIT, Product.MIS, Validity.DAY))))
				.isEqualTo("GTT_NOT_INTRADAY");
		assertThat(refusalCode(() -> planning.resolve(gttPlan("ZERODHA", EntryType.LIMIT, Product.CNC, Validity.IOC))))
				.isEqualTo("INVALID_CHOICES");
		assertThat(planning.resolve(gttPlan("ZERODHA", EntryType.LIMIT, Product.CNC, Validity.DAY)).choices().variety())
				.isEqualTo(Variety.GTT);
	}

	@Test
	void aGttEntryMayBeFarFromThePriceAndIsSentWithIt() {
		PlanRequest regular = new PlanRequest("ZERODHA", "NSE:INFY", Side.LONG, EntryType.LIMIT, new BigDecimal("1600"),
				new BigDecimal("1580"), new BigDecimal("1660"), null, new EntryChoices(Product.CNC, Variety.REGULAR,
						Validity.DAY, null, null));
		assertThat(failed(planning.check(USER, ROLES, regular))).contains("PRICE_BAND"); // 6.67% above 1500

		Decision gtt = planning.check(USER, ROLES, gttPlan("ZERODHA", EntryType.LIMIT, Product.CNC, Validity.DAY));
		assertThat(gtt.approved()).as(gtt.failures().toString()).isTrue();

		planning.submit(USER, ROLES, gttPlan("ZERODHA", EntryType.LIMIT, Product.CNC, Validity.DAY), null);
		assertThat(facts.judgedPrice()).isEqualByComparingTo("1500");
		assertThat(facts.tickSize()).isEqualByComparingTo("0.05");
	}

	@Test
	void aPlanWithoutChoicesGetsTheBrokersDefaults() {
		EntryChoices equity = planning.resolve(zerodhaPlan(null)).choices();
		EntryChoices futures = planning.resolve(choosing("ZERODHA", "NFO:NIFTY26DECFUT", null, null)).choices();
		EntryChoices paper = planning.resolve(choosing("PAPER", "NSE:INFY", null, null)).choices();

		assertThat(equity).isEqualTo(new EntryChoices(Product.CNC, Variety.REGULAR, Validity.DAY, null, null));
		assertThat(futures.product()).isEqualTo(Product.NRML);
		assertThat(paper).isEqualTo(new EntryChoices(Product.CNC, Variety.REGULAR, Validity.DAY, null, null));
	}

	@Test
	void aSubmittedPlanKeepsItsChoices() {
		// an iceberg is a limit order worth Rs 1,00,000 or more: 70 at 1500
		PlanView view = planning.submit(USER, ROLES, new PlanRequest("ZERODHA", "NSE:INFY", Side.LONG, EntryType.LIMIT,
				new BigDecimal("1500"), new BigDecimal("1490"), new BigDecimal("1530"), 70,
				new EntryChoices(null, Variety.ICEBERG, Validity.TTL, 30, 2)), null);

		assertThat(view.product()).isEqualTo(Product.CNC);
		assertThat(view.entryVariety()).isEqualTo(Variety.ICEBERG);
		assertThat(view.entryValidity()).isEqualTo(Validity.TTL);
		assertThat(view.entryValidityMinutes()).isEqualTo(30);
		assertThat(view.icebergLegs()).isEqualTo(2);
	}

	@Test
	void aMarketEntryCannotBeAnIceberg() {
		assertThat(refusalCode(() -> planning.check(USER, ROLES, choosing("ZERODHA", "NSE:INFY", 100,
				new EntryChoices(null, Variety.ICEBERG, null, null, 2))))).isEqualTo("NOT_SUPPORTED_BY_BROKER");
	}

	@Test
	void anIntradayPlanIsCheckedAgainstTodaysTimesAtEveryBroker() {
		EntryChoices mis = new EntryChoices(Product.MIS, null, null, null, null);

		// NOW is 10:30 IST: intraday entries are open until 15:00.
		Decision zerodha = planning.check(USER, ROLES, choosing("ZERODHA", "NSE:INFY", null, mis));
		assertThat(zerodha.checks()).filteredOn(c -> c.code().equals("MIS_CUTOFF")).singleElement()
				.satisfies(c -> {
					assertThat(c.passed()).isTrue();
					assertThat(c.message()).contains("15:00", "15:15", "15:25");
				});
		assertThat(planning.resolve(choosing("PAPER", "NSE:INFY", null, mis)).choices().product()).isEqualTo(Product.MIS);
		assertThat(planning.check(USER, ROLES, choosing("ZERODHA", "NSE:INFY", null, null)).checks())
				.noneMatch(c -> c.code().equals("MIS_CUTOFF"));
	}

	/** Nothing is decided, and Zerodha is not even asked for a price, for a plan its broker would refuse. */
	@Test
	void whatTheBrokerWouldRefuseIsNotDecided() {
		List<PlanRequest> refused = List.of(
				choosing("ZERODHA", "NFO:NIFTY26DECFUT", null, new EntryChoices(Product.CNC, null, null, null, null)),
				choosing("ZERODHA", "NSE:INFY", null, new EntryChoices(Product.NRML, null, null, null, null)),
				choosing("ZERODHA", "NSE:INFY", null, new EntryChoices(null, Variety.ICEBERG, null, null, 51)),
				choosing("PAPER", "NSE:INFY", null, new EntryChoices(null, null, Validity.IOC, null, null)),
				choosing("PAPER", "NSE:INFY", null, new EntryChoices(null, Variety.AMO, null, null, null)));

		for (PlanRequest plan : refused) {
			assertThat(refusalCode(() -> planning.check(USER, ROLES, plan))).as(plan.toString())
					.isEqualTo("NOT_SUPPORTED_BY_BROKER");
		}
		assertThat(refusalCode(() -> planning.check(USER, ROLES, choosing("ZERODHA", "NSE:INFY", 1,
				new EntryChoices(null, Variety.ICEBERG, null, null, 2))))).isEqualTo("ICEBERG_TOO_SMALL");
		assertThat(calls).isEmpty();
	}

	/** Choices that do not fit together, whichever the broker: they would never be stored. */
	@Test
	void choicesThatDoNotFitTogetherAreRefusedAtEveryBroker() {
		for (String broker : List.of("ZERODHA", "PAPER")) {
			for (EntryChoices choices : List.of(new EntryChoices(null, null, Validity.TTL, null, null),
					new EntryChoices(null, null, Validity.DAY, 5, null), new EntryChoices(null, null, null, 5, null),
					new EntryChoices(null, Variety.ICEBERG, null, null, null))) {
				assertThat(refusalCode(() -> planning.check(USER, ROLES, choosing(broker, "NSE:INFY", null, choices))))
						.as(broker + " " + choices).isEqualTo("INVALID_CHOICES");
			}
		}
		assertThat(calls).isEmpty();
	}

	@Test
	void theTicketIsOfferedWhatTheBrokerCanDo() {
		BrokerChoices zerodha = planning.choices("zerodha");
		BrokerChoices paper = planning.choices("PAPER");

		assertThat(zerodha.simulated()).isFalse();
		assertThat(zerodha.products()).containsExactly(Product.CNC, Product.MIS, Product.NRML, Product.MTF);
		assertThat(zerodha.defaultProduct()).containsEntry("NSE", Product.CNC).containsEntry("BSE", Product.CNC)
				.containsEntry("NFO", Product.NRML).containsEntry("MCX", Product.NRML);
		assertThat(zerodha.varieties()).containsExactly(Variety.REGULAR, Variety.AMO, Variety.ICEBERG, Variety.GTT);
		assertThat(zerodha.validities()).containsExactly(Validity.DAY, Validity.IOC, Validity.TTL);
		assertThat(zerodha.note()).contains("MIS");

		assertThat(paper.simulated()).isTrue();
		assertThat(paper.products()).containsExactly(Product.values());
		assertThat(paper.varieties()).containsExactly(Variety.REGULAR);
		assertThat(paper.validities()).containsExactly(Validity.DAY);
		assertThat(refusalCode(() -> planning.choices("FYERS"))).isEqualTo("BROKER_NOT_AVAILABLE");
	}

	// ---------------------------------------------------------------- the instrument list

	@Test
	void aZerodhaPlanIsCheckedAgainstZerodhasInstrumentList() {
		Decision listed = planning.check(USER, ROLES, zerodhaPlan(null));
		assertThat(listed.approved()).as(listed.failures().toString()).isTrue();
		assertThat(listed.checks()).extracting(Check::code).contains("LISTED", "TICK_SIZE");

		Decision offTick = planning.check(USER, ROLES, new PlanRequest("ZERODHA", "NSE:INFY", Side.LONG, EntryType.MARKET,
				null, new BigDecimal("1490.03"), new BigDecimal("1530"), null));
		assertThat(failed(offTick)).containsExactly("TICK_SIZE");

		infy = new Listing.NotListed("NSE:INFY is not on Zerodha's list of instruments.");
		assertThat(failed(planning.check(USER, ROLES, zerodhaPlan(null)))).containsExactly("LISTED");
	}

	@Test
	void aSubmittedZerodhaPlanIsSizedInWholeLots() {
		infy = new Listing.Listed("Zerodha", new BigDecimal("0.05"), 7, null);

		planning.submit(USER, ROLES, zerodhaPlan(null), null);

		assertThat(submitted.quantity() % 7).isZero();
		assertThat(submitted.quantity()).isPositive();
	}

	@Test
	void aPaperPlanIsNotCheckedAgainstAnyList() {
		paperPrices.typed(USER, "NSE:INFY", new BigDecimal("1000"));
		Decision decision = planning.check(USER, ROLES, new PlanRequest("PAPER", "NSE:INFY", Side.LONG, EntryType.MARKET,
				null, new BigDecimal("990"), new BigDecimal("1030"), null));

		assertThat(decision.checks()).extracting(Check::code).doesNotContain("LISTED", "TICK_SIZE");
		// Only its feed's lot is looked up, to price a margin; no list is checked.
		org.mockito.Mockito.verify(instruments, org.mockito.Mockito.never()).listing(anyLong(), anyString(), anyString());
	}

	// ---------------------------------------------------------------- positions and converting

	/** An open long of 10 at Zerodha in {@code product}, filled at 1480 at {@code filledAt}. */
	TradePlan openAtZerodha(Product product, String instrument, Instant filledAt) {
		PlanRequest request = new PlanRequest("ZERODHA", instrument, Side.LONG, EntryType.MARKET, null,
				new BigDecimal("1450"), new BigDecimal("1550"), 10,
				new EntryChoices(product, Variety.REGULAR, Validity.DAY, null, null));
		TradePlan plan = TradePlan.decided(USER, request,
				new Decision(true, 10, new BigDecimal("1480"), new BigDecimal("300"), List.of()), null, filledAt);
		ReflectionTestUtils.setField(plan, "id", 5L);
		plan.entryFilled(new BigDecimal("1480"), filledAt);
		when(plans.findByIdAndUserId(5L, USER)).thenReturn(Optional.of(plan));
		when(plans.findByUserIdAndStatusInOrderByIdDesc(eq(USER), any())).thenReturn(List.of(plan));
		return plan;
	}

	@Test
	void anIntradayPositionConvertsToTheProductItIsHeldOvernightIn() {
		openAtZerodha(Product.MIS, "NSE:INFY", NOW.minus(Duration.ofHours(1)));

		planning.convert(USER, ROLES, 5L, Product.CNC);

		org.mockito.Mockito.verify(manager).convert(eq(USER), eq(5L), eq(Product.CNC), any());
		assertThatThrownBy(() -> planning.convert(USER, ROLES, 5L, Product.NRML)) // shares are held as CNC
				.hasFieldOrPropertyWithValue("code", "CONVERT_NOT_ALLOWED");
		assertThatThrownBy(() -> planning.convert(USER, ROLES, 5L, Product.MIS))
				.hasFieldOrPropertyWithValue("code", "SAME_PRODUCT");
	}

	/** What converting plan 5 to {@code to} sets aside, asked as the order manager asks it: under the lock. */
	private BigDecimal marginToConvert(TradePlan plan, Product to) {
		planning.convert(USER, ROLES, 5L, to);
		@SuppressWarnings("unchecked")
		org.mockito.ArgumentCaptor<java.util.function.BiFunction<TradePlan, PaperAccount, BigDecimal>> asked =
				org.mockito.ArgumentCaptor.forClass(java.util.function.BiFunction.class);
		org.mockito.Mockito.verify(manager).convert(eq(USER), eq(5L), eq(to), asked.capture());
		return asked.getValue().apply(plan, null);
	}

	@Test
	void holdingAnIntradayPositionNeedsItsDeliveryMarginToBeAvailable() {
		TradePlan plan = openAtZerodha(Product.MIS, "NSE:INFY", NOW.minus(Duration.ofHours(1)));
		zerodhaMargin = new BigDecimal("15000"); // CNC: the full value of 10 x ₹1,500

		assertThat(marginToConvert(plan, Product.CNC)).isEqualByComparingTo("15000");
	}

	@Test
	void holdingAnIntradayPositionBeyondTheAvailableMarginIsRefused() {
		TradePlan plan = openAtZerodha(Product.MIS, "NSE:INFY", NOW.minus(Duration.ofHours(1)));
		zerodhaMargin = new BigDecimal("900000"); // far more than 80% of the ₹5,00,000 there

		assertThatThrownBy(() -> marginToConvert(plan, Product.CNC))
				.hasFieldOrPropertyWithValue("code", "INSUFFICIENT_MARGIN").hasMessageContaining("available margin");
	}

	@Test
	void onlyIntradayConvertsToOrFromAHoldingProduct() {
		openAtZerodha(Product.CNC, "NSE:INFY", NOW.minus(Duration.ofHours(1)));

		assertThatThrownBy(() -> planning.convert(USER, ROLES, 5L, Product.NRML))
				.hasFieldOrPropertyWithValue("code", "CONVERT_NOT_ALLOWED");
		planning.convert(USER, ROLES, 5L, Product.MIS); // opened today, intraday entries still open
		org.mockito.Mockito.verify(manager).convert(eq(USER), eq(5L), eq(Product.MIS), any());
	}

	@Test
	void aPositionFromAnEarlierDayCannotBecomeIntraday() {
		openAtZerodha(Product.CNC, "NSE:INFY", NOW.minus(Duration.ofDays(1)));

		assertThatThrownBy(() -> planning.convert(USER, ROLES, 5L, Product.MIS))
				.hasFieldOrPropertyWithValue("code", "CONVERT_NOT_ALLOWED");
		org.mockito.Mockito.verifyNoInteractions(manager);
	}

	@Test
	void positionsShowOursValuedAtTheLastPriceAndTheBrokersMarkedManagedOrNot() {
		openAtZerodha(Product.MIS, "NSE:INFY", NOW.minus(Duration.ofHours(1)));
		zerodhaPositions = List.of(
				new com.algotrade.orderservice.broker.model.BrokerPosition("NSE:INFY", Product.MIS, 10, new BigDecimal("1480"),
						new BigDecimal("1500"), new BigDecimal("200"), false),
				new com.algotrade.orderservice.broker.model.BrokerPosition("NSE:TCS", Product.CNC, 5, new BigDecimal("3000"),
						new BigDecimal("3010"), new BigDecimal("50"), true));

		TradingDtos.PositionsView view = portfolio.positions(USER, "zerodha");

		assertThat(view.plans()).singleElement().satisfies(p -> {
			assertThat(p.lastPrice()).isEqualByComparingTo("1500");
			assertThat(p.pnl()).isEqualByComparingTo("200"); // (1500 - 1480) × 10
			assertThat(p.protection()).isEqualTo(TradingDtos.Protection.NONE);
			assertThat(p.convertTargets()).containsExactly(Product.CNC);
		});
		assertThat(view.broker()).extracting(TradingDtos.BrokerPositionView::managed).containsExactly(true, false);
		assertThat(view.brokerError()).isNull();
	}

	@Test
	void positionsTheBrokerCannotGiveSayWhy() {
		openAtZerodha(Product.MIS, "NSE:INFY", NOW.minus(Duration.ofHours(1)));
		zerodhaFails = new BrokerDataException(Reason.NOT_LOGGED_IN, "Log in to Zerodha again.");

		TradingDtos.PositionsView view = portfolio.positions(USER, "ZERODHA");

		assertThat(view.plans()).singleElement().satisfies(p -> assertThat(p.lastPrice()).isNull());
		assertThat(view.brokerError()).isEqualTo("Log in to Zerodha again.");
		assertThat(view.priceError()).isEqualTo("Log in to Zerodha again.");
	}
}
