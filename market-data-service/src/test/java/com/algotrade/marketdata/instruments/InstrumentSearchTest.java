package com.algotrade.marketdata.instruments;

import static com.algotrade.marketdata.instruments.InstrumentIndexTest.at;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.kite.KiteHttp;

/** Search on the list in memory, and loads that never make a reader wait. */
class InstrumentSearchTest {

	static final LocalDate TODAY = LocalDate.of(2026, 12, 23);
	final InstrumentList list = Csv.snapshot();

	List<String> search(String exchange, int limit, String... words) {
		return list.search(new InstrumentList.Query(List.of(words), exchange, TODAY, limit)).stream()
				.map(Instrument::instrument).toList();
	}

	@Test
	void everyWordMustBeInTheSymbolOrTheName() {
		assertThat(search(null, 20, "INFOSYS")).containsExactly("NSE:INFY");
		assertThat(search(null, 20, "INF")).containsExactly("NSE:INFY");
		assertThat(search(null, 20, "NIFTY", "24000", "CE")).containsExactly("NFO:NIFTY26D3124000CE",
				"NFO:NIFTY27JAN24000CE");
		assertThat(search(null, 20, "NOPE")).isEmpty();
	}

	@Test
	void bestFirstStocksAndIndicesThenTheNearestExpiry() {
		assertThat(search(null, 4, "NIFTY")).containsExactly("NSE:NIFTY 50", "NSE:NIFTY BANK", "NFO:NIFTY26DECFUT",
				"NFO:NIFTY26D3123900CE");
		assertThat(search("MCX", 20, "CRUDEOIL")).containsExactly("MCX:CRUDEOIL27JAN6000CE", "MCX:CRUDEOIL27JAN6000PE",
				"MCX:CRUDEOIL27JANFUT");
	}

	@Test
	void anExpiredContractNeverShows() {
		assertThat(search(null, 50, "NIFTY")).doesNotContain("NFO:NIFTY26D1624000CE").hasSize(16);
	}

	@Test
	void aSearchStartsTheLoadInTheBackgroundAndTheOldListAnswersMeanwhile() {
		KiteHttp http = InstrumentIndexTest.loader(Csv.TEXT);
		AtomicReference<Instant> now = new AtomicReference<>(at("2026-12-23T09:00:00"));
		List<Runnable> queued = new ArrayList<>();
		InstrumentIndex index = new InstrumentIndex(InstrumentIndexTest.access(), http, InstrumentIndexTest.settings(),
				new InstrumentIndexTest.MovingClock(now), queued::add);
		InstrumentList.Query infy = new InstrumentList.Query(List.of("INFY"), null, TODAY, 5);

		assertThat(index.search(7, infy)).isEmpty(); // nothing loaded yet: it starts now
		assertThat(index.state().loading()).isTrue();
		assertThat(index.search(7, infy)).isEmpty();
		assertThat(queued).hasSize(1); // one load at a time
		verify(http, never()).instruments(any(), any());

		queued.removeFirst().run();
		assertThat(index.state().loading()).isFalse();
		assertThat(index.state().fresh()).isTrue();
		assertThat(index.search(7, infy)).extracting(Instrument::instrument).containsExactly("NSE:INFY");
		assertThat(index.listed("nse:infy")).isPresent();
		assertThat(queued).isEmpty(); // today's list: nothing more to load
	}

	@Test
	void loadNowWaitsTenMinutesAfterALoad() {
		KiteHttp http = InstrumentIndexTest.loader(Csv.TEXT);
		AtomicReference<Instant> now = new AtomicReference<>(at("2026-12-23T09:00:00"));
		InstrumentIndex index = new InstrumentIndex(InstrumentIndexTest.access(), http, InstrumentIndexTest.settings(),
				new InstrumentIndexTest.MovingClock(now), Runnable::run);
		index.refresh(7);
		index.refresh(7);
		verify(http, times(1)).instruments(any(), any());
		now.set(now.get().plusSeconds(11 * 60));
		index.refresh(7);
		verify(http, times(2)).instruments(any(), any());
	}

	@Test
	void withZerodhaDataOffNothingLoadsAndTheStateSaysWhy() {
		KiteHttp http = InstrumentIndexTest.loader(Csv.TEXT);
		InstrumentIndex index = new InstrumentIndex(new KiteAccess(false, userId -> java.util.Optional.empty()), http,
				InstrumentIndexTest.settings(), InstrumentIndexTest.fixed(at("2026-12-23T09:00:00")), Runnable::run);
		assertThat(index.state(7).problem()).contains("turned off");
		assertThat(index.search(7, new InstrumentList.Query(List.of("INFY"), null, TODAY, 5))).isEmpty();
		verify(http, never()).instruments(any(), any());
	}
}
