package com.algotrade.orderservice.instruments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.discipline.Listing;
import com.algotrade.orderservice.instruments.InstrumentCatalog.Found;
import com.algotrade.orderservice.instruments.InstrumentDtos.GroupView;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchRequest;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/** A broker's list as market-data-service keeps it: the query checked here, today's list for a plan. */
class InstrumentServiceTest {

	static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	/** 19 Dec 2026, 10:00 IST. */
	static final Instant NOW = Instant.parse("2026-12-19T04:30:00Z");
	static final ListStatus TODAYS = new ListStatus("ZERODHA", Instant.parse("2026-12-19T03:05:00Z"), 98_000, true,
			false, null);
	static final InstrumentView INFY = new InstrumentView("NSE:INFY", "NSE", "INFY", "INFOSYS", "EQ", "NSE", null, null,
			new BigDecimal("0.05"), 1);

	MutableClock clock = new MutableClock(NOW, IST);
	InstrumentCatalog catalog = mock(InstrumentCatalog.class);
	InstrumentService service;

	@BeforeEach
	void setUp() {
		service = new InstrumentService(catalog, clock);
		when(catalog.search(anyLong(), anyString(), any())).thenReturn(new SearchResult(List.of(), TODAYS));
		when(catalog.find(any(), anyString(), anyString())).thenReturn(new Found(null, TODAYS));
	}

	// ---------------------------------------------------------------- searching

	@Test
	void everyWordGoesToTheListAndTheExchangeCanBeTyped() {
		service.search(7, "zerodha", "nse:infy", null, null, null, null);
		verify(catalog).search(7, "ZERODHA", words("NSE", 20, "INFY"));
		service.search(7, "ZERODHA", "nifty 24000 ce", "nfo", null, null, 5);
		verify(catalog).search(7, "ZERODHA", words("NFO", 5, "NIFTY", "24000", "CE"));
	}

	private static SearchRequest words(String exchange, int limit, String... words) {
		return new SearchRequest(List.of(words), exchange, Set.of(), null, limit);
	}

	@Test
	void aKindOrAReadyMadeListNeedsNoWords() {
		service.search(7, "ZERODHA", null, null, Set.of(InstrumentKind.ETF), null, 100);
		verify(catalog).search(7, "ZERODHA", new SearchRequest(List.of(), null, Set.of(InstrumentKind.ETF), null, 100));
		service.search(7, "ZERODHA", "axis", null, null, "bank_nifty", null);
		verify(catalog).search(7, "ZERODHA", new SearchRequest(List.of("AXIS"), null, Set.of(), "BANK_NIFTY", 20));
		assertThatThrownBy(() -> service.search(7, "ZERODHA", "", null, null, "a b", null)).isInstanceOfSatisfying(
				TradingException.class, e -> assertThat(e.getError()).isEqualTo(TradingError.INVALID_QUERY));

		when(catalog.groups("ZERODHA")).thenReturn(List.of(new GroupView("BANK_NIFTY", "Bank Nifty", 14)))
				.thenThrow(new BrokerDataException(Reason.UNAVAILABLE, "market-data-service did not answer."));
		assertThat(service.groups("ZERODHA")).hasSize(1);
		assertThat(service.groups("ZERODHA")).isEmpty();
		assertThat(service.groups(null)).isEmpty();
	}

	@Test
	void oddCharactersAreDroppedAndTheLimitIsCapped() {
		service.search(7, "ZERODHA", "in%fy 'x' a b c d", null, null, null, 500);
		verify(catalog).search(7, "ZERODHA", words(null, 250, "INFY", "X", "A", "B"));
	}

	@Test
	void nothingToSearchForOrABadExchangeIs400() {
		assertThatThrownBy(() -> service.search(7, "ZERODHA", " %% ", null, null, null, null)).isInstanceOfSatisfying(
				TradingException.class, e -> assertThat(e.getError()).isEqualTo(TradingError.INVALID_QUERY));
		assertThatThrownBy(() -> service.search(7, "ZERODHA", "infy", "N1", null, null, null)).isInstanceOfSatisfying(
				TradingException.class, e -> assertThat(e.getError()).isEqualTo(TradingError.INVALID_EXCHANGE));
		verify(catalog, never()).search(anyLong(), anyString(), any());
	}

	@Test
	void anAccountWithNoListSearchesNothing() {
		SearchResult result = service.search(7, null, "infy", null, null, null, null);
		assertThat(result.items()).isEmpty();
		assertThat(result.list().problem()).contains("No broker gives an instrument list");
		assertThatThrownBy(() -> service.refresh(7, null)).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getError()).isEqualTo(TradingError.NO_INSTRUMENT_SOURCE));
		verify(catalog, never()).search(anyLong(), anyString(), any());
	}

	@Test
	void whenMarketDataServiceCannotAnswerTheStatusSaysWhy() {
		BrokerDataException down = new BrokerDataException(Reason.UNAVAILABLE, "market-data-service did not answer.");
		when(catalog.search(anyLong(), anyString(), any())).thenThrow(down);
		when(catalog.status(anyLong(), anyString())).thenThrow(down);
		when(catalog.refresh(anyLong(), anyString())).thenThrow(down);
		assertThat(service.search(7, "ZERODHA", "infy", null, null, null, null).list().problem()).contains("did not answer");
		assertThat(service.status(7, "ZERODHA").problem()).contains("did not answer");
		assertThatThrownBy(() -> service.refresh(7, "ZERODHA")).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getError()).isEqualTo(TradingError.NO_INSTRUMENT_SOURCE));
	}

	// ---------------------------------------------------------------- a plan's instrument

	@Test
	void aListedInstrumentGivesItsTickAndLot() {
		when(catalog.find(7L, "ZERODHA", "NSE:INFY")).thenReturn(new Found(INFY, TODAYS));
		assertThat(service.listing(7, "ZERODHA", "NSE:INFY"))
				.isEqualTo(new Listing.Listed("Zerodha", new BigDecimal("0.05"), 1, null));
	}

	@Test
	void aSymbolNotOnTheListOrExpiredIsNotListed() {
		assertThat(service.listing(7, "ZERODHA", "NSE:NOPE")).isInstanceOfSatisfying(Listing.NotListed.class,
				n -> assertThat(n.reason()).contains("not on Zerodha's list"));
		InstrumentView expired = new InstrumentView("NFO:NIFTY26D1624000CE", "NFO", "NIFTY26D1624000CE", "NIFTY", "CE",
				"NFO-OPT", LocalDate.of(2026, 12, 16), new BigDecimal("24000"), new BigDecimal("0.05"), 75);
		when(catalog.find(7L, "ZERODHA", "NFO:NIFTY26D1624000CE")).thenReturn(new Found(expired, TODAYS));
		assertThat(service.listing(7, "ZERODHA", "NFO:NIFTY26D1624000CE")).isInstanceOfSatisfying(Listing.NotListed.class,
				n -> assertThat(n.reason()).contains("expired on 2026-12-16"));
	}

	@Test
	void aCommodityIsTradedThroughTheContractItStandsFor() {
		InstrumentView crude = new InstrumentView("MCX:CRUDEOIL", "MCX", "CRUDEOIL", "CRUDEOIL", "COM", "COMMODITIES", null, null,
				BigDecimal.ONE, 1, null, null, InstrumentKind.COMMODITY, null, null, new BigDecimal("100"), "MCX:CRUDEOIL27JANFUT");
		when(catalog.find(7L, "ZERODHA", "MCX:CRUDEOIL")).thenReturn(new Found(crude, TODAYS));
		assertThat(service.listing(7, "ZERODHA", "MCX:CRUDEOIL")).isInstanceOfSatisfying(Listing.NotListed.class,
				n -> assertThat(n.reason()).contains("MCX:CRUDEOIL27JANFUT"));
	}

	@Test
	void withoutTodaysListThePlanWaitsAndIsToldWhy() {
		ListStatus loading = new ListStatus("ZERODHA", null, 0, false, true, null);
		when(catalog.find(7L, "ZERODHA", "NSE:INFY")).thenReturn(new Found(null, loading));
		assertThat(service.listing(7, "ZERODHA", "NSE:INFY")).isInstanceOfSatisfying(Listing.Unavailable.class,
				u -> assertThat(u.reason()).contains("is loading; try again"));
		ListStatus failed = new ListStatus("ZERODHA", null, 0, false, false, "Log in to Zerodha today.");
		when(catalog.find(7L, "ZERODHA", "NSE:INFY")).thenReturn(new Found(null, failed));
		assertThat(service.listing(7, "ZERODHA", "NSE:INFY")).isInstanceOfSatisfying(Listing.Unavailable.class,
				u -> assertThat(u.reason()).contains("could not be loaded: Log in to Zerodha today."));
		when(catalog.find(7L, "ZERODHA", "NSE:INFY")).thenThrow(new BrokerDataException(Reason.UNAVAILABLE, "down"));
		assertThat(service.listing(7, "ZERODHA", "NSE:INFY")).isInstanceOf(Listing.Unavailable.class);
		assertThat(service.listing(7, null, "NSE:INFY")).isInstanceOf(Listing.Unavailable.class);
	}

	@Test
	void lookupsFromTodaysListAreKeptAFewMinutesOthersAreNot() {
		when(catalog.find(7L, "ZERODHA", "NSE:INFY")).thenReturn(new Found(INFY, TODAYS));
		service.listing(7, "ZERODHA", "NSE:INFY");
		service.listing(7, "ZERODHA", "nse:infy");
		assertThat(service.find("ZERODHA", "NSE", "INFY")).contains(INFY);
		verify(catalog, times(1)).find(any(), anyString(), anyString());
		clock.advance(InstrumentService.KEPT.plus(Duration.ofSeconds(1)));
		service.listing(7, "ZERODHA", "NSE:INFY");
		verify(catalog, times(2)).find(any(), anyString(), anyString());

		ListStatus loading = new ListStatus("ZERODHA", null, 0, false, true, null);
		when(catalog.find(7L, "ZERODHA", "NSE:TCS")).thenReturn(new Found(null, loading));
		service.listing(7, "ZERODHA", "NSE:TCS");
		service.listing(7, "ZERODHA", "NSE:TCS");
		verify(catalog, times(2)).find(7L, "ZERODHA", "NSE:TCS");
	}

	@Test
	void findWithoutAUserReadsTheListAsItIs() {
		assertThat(service.find("ZERODHA", "NFO", "NIFTY26DECFUT")).isEmpty();
		verify(catalog).find(isNull(), eq("ZERODHA"), eq("NFO:NIFTY26DECFUT"));
		when(catalog.find(isNull(), eq("ZERODHA"), eq("NSE:TCS"))).thenThrow(new BrokerDataException(Reason.UNAVAILABLE,
				"down"));
		assertThat(service.find("ZERODHA", "NSE", "TCS")).isEmpty();
		assertThat(service.find(null, "NSE", "TCS")).isEmpty();
	}
}
