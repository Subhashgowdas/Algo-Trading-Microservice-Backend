package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.config.ExpiryProperties;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.support.MutableClock;

/**
 * The settlement job: when it asks, what it settles, and what it leaves to the trader. It reads only
 * the plans' snapshots and the verified close; the broker's instrument list is never asked.
 */
class ExpirySettlerTest {

	static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	static final LocalDate EXPIRY = LocalDate.parse("2026-12-29");
	static final Instant TAKEN = Instant.parse("2026-12-26T04:59:00Z");
	static final InstrumentSnapshot CALL = new InstrumentSnapshot("ZERODHA", TAKEN, "NIFTY", "CE", EXPIRY,
			new BigDecimal("24100"), 75, SettlementType.CASH, "NSE:NIFTY 50");
	static final SettlementPrice CLOSE = new SettlementPrice("NSE:NIFTY 50", new BigDecimal("24187.35"), true,
			"Kite day close of NSE:NIFTY 50 on 2026-12-29");

	/** The morning after the expiry: the day's close is final. */
	final MutableClock clock = new MutableClock(at("2026-12-30T09:00:00"), IST);
	final OrderManager manager = mock(OrderManager.class);
	final TradePlanRepository repo = mock(TradePlanRepository.class);
	final BrokerRegistry brokers = mock(BrokerRegistry.class);
	final Journal journal = mock(Journal.class);
	final List<TradePlan> plans = new ArrayList<>();
	final List<LocalDate> queried = new ArrayList<>();
	/** What the broker's settlement read gives, or throws. */
	Optional<SettlementPrice> settlement = Optional.of(CLOSE);
	BrokerDataException settlementFails;
	final List<String> asked = new ArrayList<>();
	ExpirySettler job;

	static Instant at(String ist) {
		return LocalDateTime.parse(ist).atZone(IST).toInstant();
	}

	void now(String ist) {
		clock.setInstant(at(ist));
	}

	@BeforeEach
	void setUp() {
		when(manager.isReady()).thenReturn(true);
		when(repo.findByExpiryLessThanEqualAndStatusInOrderById(any(), any())).thenAnswer(call -> {
			LocalDate day = call.getArgument(0);
			queried.add(day);
			return plans.stream().filter(p -> p.getExpiry() != null && !p.getExpiry().isAfter(day)).toList();
		});
		BrokerPrices prices = new BrokerPrices() {
			@Override
			public Optional<com.algotrade.orderservice.discipline.Quote> quote(long userId, String instrument) {
				return Optional.empty();
			}

			@Override
			public java.util.Map<String, com.algotrade.orderservice.broker.model.DayQuote> dayQuotes(long userId,
					java.util.Collection<String> instruments) {
				return java.util.Map.of();
			}

			@Override
			public Optional<SettlementPrice> settlementPrice(long userId, String spot, LocalDate day) {
				asked.add(spot + " " + day);
				if (settlementFails != null) {
					throw settlementFails;
				}
				return settlement;
			}
		};
		Broker broker = mock(Broker.class);
		when(broker.prices()).thenReturn(prices);
		when(brokers.find(anyString())).thenReturn(Optional.of(broker));
		job = new ExpirySettler(manager, repo, brokers,
				new ExpiryHours(ExpiryProperties.defaults(), new TradingProperties(IST)), journal, new TradingProperties(IST),
				clock);
	}

	/** An open plan on {@code instrument} at {@code broker}, with its {@code snapshot} (null: shares). */
	TradePlan open(long id, String broker, String instrument, InstrumentSnapshot snapshot) {
		TradePlan plan = TradePlan.decided(7, new PlanRequest(broker, instrument, Side.LONG, EntryType.MARKET, null,
				new BigDecimal("90"), new BigDecimal("110"), 75), new Decision(true, 75, new BigDecimal("100"),
						new BigDecimal("750"), List.of()), Instant.parse("2026-12-26T05:00:00Z"));
		ReflectionTestUtils.setField(plan, "id", id);
		plan.entryFilled(new BigDecimal("100"), Instant.parse("2026-12-26T05:00:01Z"));
		plan.keep(new PlanFacts(null, null, snapshot, null, null));
		plans.add(plan);
		return plan;
	}

	@Test
	void anNseContractIsSettledOnTheVerifiedCloseOfItsSpotOnceTheDayIsOver() {
		open(1, "ZERODHA", "NFO:NIFTY26D2924100CE", CALL);
		now("2026-12-29T23:59:00"); // stopped trading, but the day is not over
		job.tick();
		assertThat(asked).isEmpty();

		now("2026-12-30T00:01:00");
		job.tick();

		assertThat(asked).containsExactly("NSE:NIFTY 50 2026-12-29");
		verify(manager).settle(7, 1, CLOSE, null, false);
		assertThat(queried).contains(LocalDate.parse("2026-12-30"));
	}

	@Test
	void paperIsSettledOnItsOwnSideTheSameWay() {
		open(2, "PAPER", "NFO:NIFTY26D2924100CE", CALL);

		job.tick();

		assertThat(asked).containsExactly("NSE:NIFTY 50 2026-12-29"); // once, though the job walks both sides
		verify(manager).settle(7, 2, CLOSE, null, false);
	}

	@Test
	void aStockContractAsksForTheStocksClose() {
		open(1, "ZERODHA", "NFO:INFY26D291500CE", new InstrumentSnapshot("ZERODHA", TAKEN, "INFY", "CE", EXPIRY,
				new BigDecimal("1500"), 400, SettlementType.PHYSICAL, "NSE:INFY"));

		job.tick();

		assertThat(asked).containsExactly("NSE:INFY 2026-12-29");
	}

	@Test
	void aCloseNotOutYetIsWaitedForAndAlertedTheSecondDay() {
		open(1, "ZERODHA", "NFO:NIFTY26D2924100CE", CALL);
		settlement = Optional.empty();

		job.tick();

		verify(manager, never()).settle(anyLong(), anyLong(), any(), any(), anyBoolean());
		verify(journal, never()).alert(anyLong(), anyLong(), any(), any(), anyString());

		now("2026-12-31T09:00:00");
		job.tick();
		verify(journal, times(1)).alert(eq(7L), eq(1L), eq(null), eq(JournalEvent.EXPIRY_UNSETTLED), anyString());
	}

	@Test
	void aPriceThatIsNotVerifiedIsNeverSettled() {
		open(1, "ZERODHA", "NFO:NIFTY26D2924100CE", CALL);
		settlement = Optional.of(new SettlementPrice("NSE:NIFTY 50", new BigDecimal("24187.35"), false, "a tick"));

		job.tick();

		assertThat(asked).hasSize(1);
		verify(manager, never()).settle(anyLong(), anyLong(), any(), any(), anyBoolean());
	}

	@Test
	void aPriceThatCannotBeReadIsAlertedOnceAndAskedAgainLater() {
		open(1, "ZERODHA", "NFO:NIFTY26D2924100CE", CALL);
		settlementFails = new BrokerDataException(Reason.NOT_LOGGED_IN, "Log in to Zerodha today.");

		job.tick();
		job.tick();
		clock.advance(ExpirySettler.RETRY_AFTER);
		job.tick();

		assertThat(asked).hasSize(2);
		verify(journal, times(1)).alert(eq(7L), eq(1L), eq(null), eq(JournalEvent.EXPIRY_UNSETTLED), anyString());

		settlementFails = null;
		clock.advance(ExpirySettler.RETRY_AFTER);
		job.tick();
		verify(manager).settle(7, 1, CLOSE, null, false);
	}

	@Test
	void aContractWithoutASettlementSpotIsLeftToTheTraderWithAnAlertADay() {
		open(1, "ZERODHA", "MCX:CRUDEOIL26DECFUT", new InstrumentSnapshot("ZERODHA", TAKEN, "CRUDEOIL", "FUT",
				LocalDate.parse("2026-12-28"), null, 100, null, null));

		job.tick();
		job.tick();

		assertThat(asked).isEmpty();
		verify(journal, times(1)).alert(eq(7L), eq(1L), eq(null), eq(JournalEvent.EXPIRY_UNSETTLED), anyString());
		verify(manager, never()).settle(anyLong(), anyLong(), any(), any(), anyBoolean());

		clock.advance(Duration.ofDays(1));
		job.tick();
		verify(journal, times(2)).alert(eq(7L), eq(1L), eq(null), eq(JournalEvent.EXPIRY_UNSETTLED), anyString());
	}

	@Test
	void aWaitingEntryIsCancelledOnceItsContractStopsTrading() {
		now("2026-12-29T15:29:00");
		TradePlan waiting = TradePlan.decided(7, new PlanRequest("ZERODHA", "NFO:NIFTY26D2924100CE", Side.LONG,
				EntryType.LIMIT, new BigDecimal("95"), new BigDecimal("90"), new BigDecimal("110"), 75),
				new Decision(true, 75, new BigDecimal("95"), new BigDecimal("375"), List.of()), clock.instant());
		ReflectionTestUtils.setField(waiting, "id", 3L);
		waiting.keep(new PlanFacts(null, null, CALL, null, null));
		plans.add(waiting);
		job.tick();
		verify(manager, never()).expireWaiting(anyLong(), anyLong());

		now("2026-12-29T15:30:00");
		job.tick();

		verify(manager).expireWaiting(7, 3);
		assertThat(asked).isEmpty();
	}

	@Test
	void onlyPlansExpiredByTodayAreRead() {
		open(5, "ZERODHA", "NSE:INFY", null);
		open(6, "ZERODHA", "NFO:NIFTY27JAN24100CE", new InstrumentSnapshot("ZERODHA", TAKEN, "NIFTY", "CE",
				LocalDate.parse("2027-01-26"), new BigDecimal("24100"), 75, SettlementType.CASH, "NSE:NIFTY 50"));

		job.tick();

		assertThat(queried).containsOnly(LocalDate.parse("2026-12-30"));
		assertThat(asked).isEmpty();
		verify(manager, never()).settle(anyLong(), anyLong(), any(), any(), anyBoolean());
	}

	@Test
	void nothingRunsBeforeRecoveryIsDone() {
		open(1, "ZERODHA", "NFO:NIFTY26D2924100CE", CALL);
		when(manager.isReady()).thenReturn(false);

		job.tick();

		assertThat(asked).isEmpty();
	}
}
