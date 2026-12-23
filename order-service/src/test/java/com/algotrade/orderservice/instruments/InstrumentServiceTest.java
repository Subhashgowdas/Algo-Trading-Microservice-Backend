package com.algotrade.orderservice.instruments;

import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;

import com.algotrade.orderservice.discipline.Listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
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
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.InstrumentSource;
import com.algotrade.orderservice.broker.ListedInstrument;
import com.algotrade.orderservice.instruments.InstrumentStore.Loaded;
import com.algotrade.orderservice.instruments.InstrumentStore.Query;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.TradingException;

class InstrumentServiceTest {

	static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	/** 19 Dec 2026, 10:00 IST. */
	static final Instant NOW = Instant.parse("2026-12-19T04:30:00Z");
	/** 19 Dec 2026, 08:30 IST: today's list is out. */
	static final Instant LIST_OUT = Instant.parse("2026-12-19T03:00:00Z");

	MutableClock clock = new MutableClock(NOW, IST);
	InstrumentStore store = mock(InstrumentStore.class);
	InstrumentSource source = mock(InstrumentSource.class);
	List<Runnable> queued = new ArrayList<>();
	Executor executor = queued::add;
	InstrumentProperties properties = new InstrumentProperties(LocalTime.of(8, 30), 3, Duration.ofMinutes(5));
	InstrumentService service;

	@BeforeEach
	void setUp() {
		when(source.code()).thenReturn("ZERODHA");
		service = new InstrumentService(store, List.of(source), clock, properties, executor);
		when(store.loaded("ZERODHA")).thenReturn(Optional.empty());
		when(store.search(any())).thenReturn(List.of());
	}

	void loadedAt(Instant at) {
		when(store.loaded("ZERODHA")).thenReturn(Optional.of(new Loaded(at, 98_000)));
	}

	void runQueued() {
		List<Runnable> now = List.copyOf(queued);
		queued.clear();
		now.forEach(Runnable::run);
	}

	static List<ListedInstrument> rows(int n) {
		return Collections.nCopies(n, new ListedInstrument("NSE", "INFY", "INFOSYS", "EQ", "NSE", null, null,
				new BigDecimal("0.05"), 1, 408065));
	}

	// ---------------------------------------------------------------- searching

	@Test
	void everyWordMustMatchAndTheExchangeCanBeTyped() {
		loadedAt(LIST_OUT);

		service.search(7, "ZERODHA", "  nse:infy ", null, null);
		service.search(7, "ZERODHA", "nifty 24000 ce", "nfo", 5);

		ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
		verify(store, times(2)).search(query.capture());
		assertThat(query.getAllValues().get(0)).isEqualTo(
				new Query("ZERODHA", "NSE", List.of("INFY"), LocalDate.of(2026, 12, 19), 20));
		assertThat(query.getAllValues().get(1)).isEqualTo(
				new Query("ZERODHA", "NFO", List.of("NIFTY", "24000", "CE"), LocalDate.of(2026, 12, 19), 5));
	}

	@Test
	void oddCharactersAreDroppedAndTheLimitIsCapped() {
		loadedAt(LIST_OUT);

		service.search(7, "ZERODHA", "m&m' %_ a b c d e", null, 500);

		ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
		verify(store).search(query.capture());
		assertThat(query.getValue().words()).containsExactly("M&M", "_", "A", "B");
		assertThat(query.getValue().limit()).isEqualTo(50);
	}

	@Test
	void nothingToSearchForIs400() {
		assertThatThrownBy(() -> service.search(7, "ZERODHA", " %% ", null, null)).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("INVALID_QUERY"));
		assertThatThrownBy(() -> service.search(7, "ZERODHA", "infy", "N1", null)).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("INVALID_EXCHANGE"));
	}

	// ---------------------------------------------------------------- keeping it current

	@Test
	void aSearchBeforeTodaysListIsLoadedStartsTheLoadInTheBackground() {
		loadedAt(LIST_OUT.minus(Duration.ofHours(1))); // yesterday's list, loaded at 07:30 today
		when(source.download(7)).thenReturn(rows(5));

		var result = service.search(7, "ZERODHA", "infy", null, null);

		assertThat(result.list().fresh()).isFalse();
		assertThat(result.list().loading()).isTrue(); // the old list answers meanwhile
		runQueued();
		verify(store).replace(eq("ZERODHA"), anyList(), eq(7L), eq(NOW));
	}

	@Test
	void aListLoadedSinceTheNewOneCameOutIsNotLoadedAgain() {
		loadedAt(LIST_OUT.plusSeconds(60));

		assertThat(service.status(7, "ZERODHA").fresh()).isTrue();
		assertThat(queued).isEmpty();
	}

	@Test
	void beforeTheNewListIsOutYesterdaysCountsAsCurrent() {
		clock.advance(Duration.ofMinutes(-150)); // 07:30 IST
		loadedAt(Instant.parse("2026-12-18T03:30:00Z")); // 09:00 IST yesterday

		assertThat(service.status(7, "ZERODHA").fresh()).isTrue();
		assertThat(queued).isEmpty();
	}

	@Test
	void onlyOneLoadRunsAtATime() {
		service.status(7, "ZERODHA");
		service.status(8, "ZERODHA");
		service.refresh(9, "ZERODHA");

		assertThat(queued).hasSize(1);
	}

	@Test
	void notLoggedInIsShownAndNotRetriedAtOnce() {
		when(source.download(7)).thenThrow(new BrokerDataException(Reason.NOT_LOGGED_IN,
				"Log in to Zerodha today to load the instrument list."));

		service.status(7, "ZERODHA");
		runQueued();

		var status = service.status(7, "ZERODHA");
		assertThat(status.problem()).contains("Log in to Zerodha");
		assertThat(status.loading()).isFalse();
		assertThat(queued).isEmpty(); // waits retry-after

		clock.advance(Duration.ofMinutes(6));
		service.status(7, "ZERODHA");
		assertThat(queued).hasSize(1);
	}

	@Test
	void aListFarTooShortIsNotSaved() {
		when(source.download(7)).thenReturn(rows(2));

		service.status(7, "ZERODHA");
		runQueued();

		verify(store, never()).replace(anyString(), anyList(), anyLong(), any());
		assertThat(service.status(7, "ZERODHA").problem()).contains("only 2 instruments");
	}

	@Test
	void aFailedSaveKeepsThePreviousList() {
		when(source.download(7)).thenReturn(rows(5));
		org.mockito.Mockito.doThrow(new IllegalStateException("disk full")).when(store)
				.replace(anyString(), anyList(), anyLong(), any());

		service.status(7, "ZERODHA");
		runQueued();

		assertThat(service.status(7, "ZERODHA").problem()).contains("previous list is kept");
	}

	@Test
	void loadNowRunsEvenAfterAFailureButNotRightAfterALoad() {
		when(source.download(7)).thenThrow(new BrokerDataException(Reason.UNAVAILABLE, "no answer"));
		service.status(7, "ZERODHA");
		runQueued();

		service.refresh(7, "ZERODHA"); // the trader asks: try again now
		assertThat(queued).hasSize(1);
		queued.clear();

		loadedAt(NOW.minus(Duration.ofMinutes(3)));
		service.refresh(7, "ZERODHA");
		assertThat(queued).isEmpty();
	}

	@Test
	void withZerodhaOffThereIsNothingToLoad() {
		InstrumentService off = new InstrumentService(store, List.of(), clock, properties, executor);

		assertThat(off.status(7, "ZERODHA").problem()).contains("switched off");
		assertThat(queued).isEmpty();
		assertThatThrownBy(() -> off.refresh(7, "ZERODHA")).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("NO_INSTRUMENT_SOURCE"));
	}

	// ---------------------------------------------------------------- what the engine is told

	static InstrumentView future(java.time.LocalDate expiry) {
		return new InstrumentView("NFO:NIFTY26DECFUT", "NFO", "NIFTY26DECFUT", "NIFTY", "FUT", "NFO-FUT", expiry, null,
				new BigDecimal("0.05"), 75);
	}

	@Test
	void aListedInstrumentGivesItsTickAndLot() {
		loadedAt(LIST_OUT);
		when(store.find("ZERODHA", "NFO", "NIFTY26DECFUT")).thenReturn(Optional.of(future(java.time.LocalDate.parse("2026-12-29"))));

		assertThat(service.listing(7, "ZERODHA", "NFO:NIFTY26DECFUT")).isEqualTo(
				new Listing.Listed("Zerodha", new BigDecimal("0.05"), 75, java.time.LocalDate.parse("2026-12-29")));
		assertThat(queued).isEmpty();
	}

	@Test
	void aSymbolNotOnTheListOrExpiredIsNotListed() {
		loadedAt(LIST_OUT);
		when(store.find(any(), any(), any())).thenReturn(Optional.empty());
		when(store.find("ZERODHA", "NFO", "NIFTY26DECFUT")).thenReturn(Optional.of(future(java.time.LocalDate.parse("2026-12-18"))));

		assertThat(service.listing(7, "ZERODHA", "NSE:INFYY")).isInstanceOfSatisfying(Listing.NotListed.class,
				n -> assertThat(n.reason()).contains("NSE:INFYY", "Zerodha"));
		assertThat(service.listing(7, "ZERODHA", "NFO:NIFTY26DECFUT")).isInstanceOfSatisfying(Listing.NotListed.class,
				n -> assertThat(n.reason()).contains("expired on 2026-12-18"));
		assertThat(service.listing(7, "ZERODHA", "NOCOLON")).isInstanceOf(Listing.NotListed.class);
	}

	@Test
	void withoutTodaysListTheLoadStartsAndThePlanWaits() throws Exception {
		loadedAt(LIST_OUT.minus(Duration.ofDays(1))); // yesterday's list

		assertThat(service.listing(7, "ZERODHA", "NSE:INFY")).isInstanceOfSatisfying(Listing.Unavailable.class,
				u -> assertThat(u.reason()).contains("loading"));
		assertThat(queued).hasSize(1);
		verify(store, never()).find(any(), any(), any());

		when(source.download(7)).thenThrow(new com.algotrade.orderservice.broker.BrokerDataException(
				com.algotrade.orderservice.broker.BrokerDataException.Reason.NOT_LOGGED_IN, "Not logged in to Zerodha today."));
		runQueued();
		assertThat(service.listing(7, "ZERODHA", "NSE:INFY")).isInstanceOfSatisfying(Listing.Unavailable.class,
				u -> assertThat(u.reason()).contains("could not be loaded").contains("Not logged in"));
	}

	@Test
	void eachBrokersListIsItsOwnAndLoadsOnItsOwn() {
		InstrumentSource fyers = mock(InstrumentSource.class);
		when(fyers.code()).thenReturn("FYERS");
		when(store.loaded("FYERS")).thenReturn(Optional.empty());
		InstrumentService two = new InstrumentService(store, List.of(source, fyers), clock, properties, executor);

		two.status(7, "ZERODHA");
		two.status(7, "fyers"); // a load of one broker does not hold up the other's
		assertThat(queued).hasSize(2);
		when(source.download(7)).thenReturn(rows(5));
		when(fyers.download(7)).thenThrow(new BrokerDataException(Reason.NOT_LOGGED_IN, "Log in to Fyers."));
		runQueued();

		verify(store).replace(eq("ZERODHA"), anyList(), eq(7L), eq(NOW));
		verify(store, never()).replace(eq("FYERS"), anyList(), anyLong(), any());
		assertThat(two.status(7, "FYERS").problem()).contains("Log in to Fyers");
		assertThat(two.status(7, "ZERODHA").problem()).isNull();

		loadedAt(LIST_OUT);
		two.search(7, "ZERODHA", "infy", null, null);
		ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
		verify(store).search(query.capture());
		assertThat(query.getValue().brokerCode()).isEqualTo("ZERODHA");
		assertThat(two.search(7, "FYERS", "infy", null, null).list().brokerCode()).isEqualTo("FYERS");
	}

	@Test
	void anAccountWithNoListSearchesNothing() {
		var result = service.search(7, null, "infy", null, null);

		assertThat(result.items()).isEmpty();
		assertThat(result.list().problem()).contains("No broker");
		verify(store, never()).search(any());
	}

	@Test
	void aBrokerWithoutAListCannotBeChecked() {
		InstrumentService off = new InstrumentService(store, List.of(), clock, properties, executor);

		assertThat(off.listing(7, "ZERODHA", "NSE:INFY")).isInstanceOf(Listing.Unavailable.class);
		assertThat(service.listing(7, "FYERS", "NSE:INFY")).isInstanceOf(Listing.Unavailable.class);
	}
}
