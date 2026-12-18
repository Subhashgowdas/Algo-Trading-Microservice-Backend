package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.broker.BrokerData;
import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.BrokerDataException.Reason;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.killswitch.KillSwitchService;
import com.algotrade.orderservice.killswitch.KillSwitchView;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.paper.PaperExchange;
import com.algotrade.orderservice.paper.PaperPriceBook;
import com.algotrade.orderservice.settings.SettingsService;
import com.algotrade.orderservice.support.DefaultRules;
import com.algotrade.orderservice.trading.TradingDtos.StatusView;

/**
 * A ZERODHA plan judged on Zerodha's price and funds, with the real rules, account state and
 * engine; only the broker's data is a stand-in.
 */
class TradingServiceLiveTest {

	static final long USER = 7;
	static final Instant NOW = Instant.parse("2026-12-18T05:00:00Z");

	final Clock clock = Clock.fixed(NOW, ZoneId.of("Asia/Kolkata"));
	final List<String> calls = new ArrayList<>();
	final List<TradePlan> recent = new ArrayList<>();
	final PaperPriceBook paperPrices = new PaperPriceBook(clock);
	final OrderManager manager = mock(OrderManager.class);
	final TradePlanRepository plans = mock(TradePlanRepository.class);

	/** What Zerodha says, or why it cannot. */
	BigDecimal zerodhaPrice = new BigDecimal("1500");
	BigDecimal zerodhaFunds = new BigDecimal("500000");
	BrokerDataException zerodhaFails;
	Decision submitted;

	TradingService service;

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

		SettingsService settings = mock(SettingsService.class);
		when(settings.resolvedForTrader(anyLong(), anyString())).thenReturn(DefaultRules.VALUES);
		when(plans.recentAndActive(eq(USER), any(), any())).thenReturn(recent);
		KillSwitchService killSwitches = mock(KillSwitchService.class);
		when(killSwitches.view(anyLong())).thenReturn(new KillSwitchView(false, null, null, null, false, null));

		PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
		when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());

		BrokerData zerodha = new BrokerData() {
			@Override
			public String code() {
				return "ZERODHA";
			}

			@Override
			public Optional<Quote> quote(long userId, String instrument) {
				calls.add("quote");
				if (zerodhaFails != null) {
					throw zerodhaFails;
				}
				return Optional.ofNullable(zerodhaPrice).map(p -> new Quote(instrument, p, NOW));
			}

			@Override
			public BigDecimal availableFunds(long userId, String instrument) {
				calls.add("funds");
				if (zerodhaFails != null) {
					throw zerodhaFails;
				}
				return zerodhaFunds;
			}
		};

		BrokerOrderRepository orders = mock(BrokerOrderRepository.class);
		when(manager.submit(anyLong(), any(), any(), any())).thenAnswer(call -> {
			Function<PaperAccount, Decision> decider = call.getArgument(3);
			submitted = decider.apply(accounts.locked(USER));
			TradePlan plan = TradePlan.decided(USER, call.getArgument(1), submitted, call.getArgument(2), NOW);
			ReflectionTestUtils.setField(plan, "id", 1L);
			when(plans.findByIdAndUserId(1L, USER)).thenReturn(Optional.of(plan));
			return 1L;
		});

		service = new TradingService(settings, new AccountStateService(plans, clock), accounts, paperPrices,
				mock(PaperExchange.class), manager, killSwitches, plans, orders, mock(OrderEventRepository.class), clock,
				tx, List.of(zerodha));
	}

	static PlanRequest zerodhaPlan(Integer quantity) {
		return new PlanRequest("ZERODHA", "NSE:INFY", Side.LONG, EntryType.MARKET, null, new BigDecimal("1490"),
				new BigDecimal("1530"), quantity, "breakout above the range");
	}

	static List<String> failed(Decision decision) {
		return decision.failures().stream().map(Check::code).toList();
	}

	@Test
	void theBrokersOnOfferArePaperThenTheLiveOnesSwitchedOn() {
		assertThat(service.brokers()).containsExactly("PAPER", "ZERODHA");
	}

	@Test
	void aZerodhaPlanIsJudgedOnZerodhasPriceAndFunds() {
		paperPrices.update("NSE:INFY", new BigDecimal("900")); // the paper price must not be used

		Decision decision = service.check(USER, zerodhaPlan(null));

		assertThat(decision.approved()).as(decision.failures().toString()).isTrue();
		assertThat(decision.entryPrice()).isEqualByComparingTo("1500");
		// ₹5,00,000 at Zerodha: 80% deployable is ₹4,00,000; the largest position (20%) is ₹80,000 = 53 at ₹1,500.
		assertThat(decision.quantity()).isEqualTo(53);
	}

	@Test
	void notEnoughFundsAtZerodhaIsRefused() {
		zerodhaFunds = new BigDecimal("50000");

		Decision decision = service.check(USER, zerodhaPlan(40)); // ₹60,000

		assertThat(decision.approved()).isFalse();
		assertThat(failed(decision)).contains("POSITION_SIZE");
	}

	@Test
	void anInstrumentZerodhaHasNoPriceForIsRefused() {
		zerodhaPrice = null;

		assertThat(failed(service.check(USER, zerodhaPlan(null)))).contains("PRICE_AVAILABLE");
	}

	@Test
	void zerodhaIsAskedBeforeTheLockAndNeverInsideIt() {
		service.submit(USER, zerodhaPlan(null), "ticket-0001");

		assertThat(calls).containsExactly("quote", "funds", "lock");
		assertThat(submitted.approved()).isTrue();
	}

	@Test
	void withoutAZerodhaLoginNothingIsDecided() {
		zerodhaFails = new BrokerDataException(Reason.NOT_LOGGED_IN, "Not logged in to Zerodha today: log in first.");

		assertThatThrownBy(() -> service.check(USER, zerodhaPlan(null))).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("BROKER_LOGIN_REQUIRED"));
		assertThatThrownBy(() -> service.submit(USER, zerodhaPlan(null), null)).isInstanceOf(TradingException.class);
		assertThat(calls).doesNotContain("lock");
	}

	@Test
	void zerodhaNotAnsweringIsUnavailable() {
		zerodhaFails = new BrokerDataException(Reason.UNAVAILABLE, "Zerodha did not answer for the price of NSE:INFY.");

		assertThatThrownBy(() -> service.check(USER, zerodhaPlan(null))).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("BROKER_DATA_UNAVAILABLE"));
	}

	@Test
	void aBrokerThatIsNotSwitchedOnIsRefused() {
		PlanRequest fyers = new PlanRequest("FYERS", "NSE:INFY", Side.LONG, EntryType.MARKET, null,
				new BigDecimal("1490"), new BigDecimal("1530"), null, "breakout above the range");

		assertThatThrownBy(() -> service.check(USER, fyers)).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("BROKER_NOT_AVAILABLE"));
	}

	@Test
	void paperPlansStillUseThePaperBook() {
		paperPrices.update("NSE:INFY", new BigDecimal("1000"));
		PlanRequest paper = new PlanRequest("PAPER", "NSE:INFY", Side.LONG, EntryType.MARKET, null,
				new BigDecimal("990"), new BigDecimal("1030"), null, "breakout above the range");

		Decision decision = service.check(USER, paper);

		assertThat(decision.entryPrice()).isEqualByComparingTo("1000");
		assertThat(calls).doesNotContain("quote", "funds");
	}

	@Test
	void theStatusShowsZerodhasFunds() {
		StatusView status = service.status(USER, "zerodha");

		assertThat(status.account().startingCapital()).isNull();
		assertThat(status.account().cash()).isEqualByComparingTo("500000");
		assertThat(status.discipline().deployableCapital()).isEqualByComparingTo("400000");
		assertThat(calls).containsExactly("funds", "lock");
	}
}
