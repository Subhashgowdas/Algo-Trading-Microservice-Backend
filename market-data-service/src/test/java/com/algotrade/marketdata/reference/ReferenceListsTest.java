package com.algotrade.marketdata.reference;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentKind;

/** Telling shares, ETFs, bonds and contracts apart, and loading the exchange's lists behind everyone's back. */
class ReferenceListsTest {

	static final Instant NOW = Instant.parse("2026-12-26T05:00:00Z");
	final ReferenceLists lists = new ReferenceLists(NOW, Set.of("GOLD1"), Map.of("INFY", "Information Technology"),
			List.of());

	static Instrument row(String exchange, String symbol, String name, String type, String segment) {
		return new Instrument(1, exchange, symbol, name, type, segment,
				type.equals("EQ") ? null : LocalDate.parse("2026-12-31"), null, new BigDecimal("0.05"), 1);
	}

	@Test
	void eachRowOfKitesListIsWhatATraderWouldCallIt() {
		assertThat(lists.kindOf(row("NSE", "INFY", "INFOSYS", "EQ", "NSE"))).isEqualTo(InstrumentKind.STOCK);
		assertThat(lists.kindOf(row("NSE", "BAJAJ-AUTO", "BAJAJ AUTO", "EQ", "NSE"))).isEqualTo(InstrumentKind.STOCK);
		assertThat(lists.kindOf(row("NSE", "XYZ-BE", "XYZ", "EQ", "NSE"))).isEqualTo(InstrumentKind.STOCK);
		assertThat(lists.kindOf(row("NSE", "GOLD1", "KOTAK GOLD", "EQ", "NSE"))).isEqualTo(InstrumentKind.ETF);
		assertThat(lists.kindOf(row("NSE", "NIFTYBEES", "NIP IND ETF NIFTY BEES", "EQ", "NSE"))).isEqualTo(InstrumentKind.ETF);
		assertThat(lists.kindOf(row("NSE", "738GS2027-GS", "GOI LOAN 7.38%", "EQ", "NSE"))).isEqualTo(InstrumentKind.OTHER);
		assertThat(lists.kindOf(row("NSE", "NIFTY 50", "NIFTY 50", "EQ", "INDICES"))).isEqualTo(InstrumentKind.INDEX);
		assertThat(lists.kindOf(row("NFO", "INFY26DECFUT", "INFY", "FUT", "NFO-FUT"))).isEqualTo(InstrumentKind.FUTURE);
		assertThat(lists.kindOf(row("NFO", "INFY26DEC1500CE", "INFY", "CE", "NFO-OPT"))).isEqualTo(InstrumentKind.OPTION);
	}

	@Test
	void aContractIsInTheSectorOfItsCompany() {
		assertThat(lists.sectorOf(row("NSE", "INFY", "INFOSYS", "EQ", "NSE"))).isEqualTo("Information Technology");
		assertThat(lists.sectorOf(row("BSE", "INFY", "INFOSYS", "EQ", "BSE"))).isEqualTo("Information Technology");
		assertThat(lists.sectorOf(row("NFO", "INFY26DECFUT", "INFY", "FUT", "NFO-FUT"))).isEqualTo("Information Technology");
		assertThat(lists.sectorOf(row("NFO", "NIFTY26DECFUT", "NIFTY", "FUT", "NFO-FUT"))).isNull();
	}

	@Test
	void theFirstReaderStartsTheLoadAndAFailedOneKeepsWhatIsKnown() {
		AtomicReference<Instant> now = new AtomicReference<>(NOW);
		Clock clock = new Clock() {
			@Override public ZoneId getZone() { return ZoneId.of("Asia/Kolkata"); }
			@Override public Clock withZone(ZoneId zone) { return this; }
			@Override public Instant instant() { return now.get(); }
		};
		List<Runnable> queued = new ArrayList<>();
		List<Object> answers = new ArrayList<>(List.of(lists, new IllegalStateException("NSE is away"), lists));
		ReferenceIndex index = new ReferenceIndex(at -> {
			if (answers.removeFirst() instanceof RuntimeException e) {
				throw e;
			}
			return lists;
		}, References.settings(true), clock, queued::add);

		assertThat(index.current()).isSameAs(ReferenceLists.NONE);
		index.current();
		assertThat(queued).as("one load at a time").hasSize(1);
		queued.removeFirst().run();
		assertThat(index.current()).isSameAs(lists);
		assertThat(queued).isEmpty();

		now.set(NOW.plus(Duration.ofHours(25)));
		assertThat(index.current()).isSameAs(lists);
		queued.removeFirst().run(); // fails
		assertThat(index.current()).isSameAs(lists);
		assertThat(queued).as("not again before the wait is over").isEmpty();
		now.set(NOW.plus(Duration.ofHours(26)));
		index.current();
		assertThat(queued).hasSize(1);
	}

	@Test
	void switchedOffNothingIsEverRead() {
		ReferenceIndex index = new ReferenceIndex(at -> {
			throw new AssertionError("must not load");
		}, References.settings(false), Clock.systemUTC(), Runnable::run);
		assertThat(index.current()).isSameAs(ReferenceLists.NONE);
	}
}
