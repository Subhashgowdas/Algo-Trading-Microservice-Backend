package com.algotrade.marketdata.instruments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.broker.BrokerHttp;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.kite.InstrumentCsv;
import com.algotrade.marketdata.kite.KiteFeed;
import com.algotrade.marketdata.kite.KiteHttp;
import com.algotrade.marketdata.kite.KiteInstruments;
import com.algotrade.marketdata.port.InstrumentSource;
import com.algotrade.security.brokersession.BrokerSession;

/** Kite's instrument list: parsed, indexed for the option chain, and loaded once a day. */
class InstrumentIndexTest {

	static final ZoneId IST = ZoneId.of("Asia/Kolkata");

	@Test
	void theListKeepsIndicesStocksFuturesAndOptionsAndSkipsWhatItCannotRead() throws Exception {
		InstrumentSource.Rows parsed = InstrumentCsv.parse(new StringReader(Csv.TEXT));
		assertThat(parsed.skipped()).isEqualTo(1);
		InstrumentList s = Csv.snapshot();
		Instrument nifty = s.byName().get("NSE:NIFTY 50");
		assertThat(nifty.isIndex()).isTrue();
		assertThat(nifty.token()).isEqualTo(256265);
		Instrument ce = s.byName().get("NFO:NIFTY26D3124000CE");
		assertThat(ce.isOption()).isTrue();
		assertThat(ce.isCall()).isTrue();
		assertThat(ce.strike()).isEqualByComparingTo("24000");
		assertThat(ce.lotSize()).isEqualTo(75);
		assertThat(ce.hasOpenInterest()).isTrue();
		assertThat(s.byToken().get(20000003L)).isEqualTo(ce);
		assertThat(s.byName().get("NSE:INFY").hasOpenInterest()).isFalse();
	}

	@Test
	void optionsAreGroupedByUnderlyingAndExpiryInStrikeOrder() {
		InstrumentIndex index = index(loader(Csv.TEXT), at("2026-12-23T10:00:00"));
		assertThat(index.underlyings(1, "NFO")).containsExactly("NIFTY");
		assertThat(index.underlyings(1, "MCX")).containsExactly("CRUDEOIL");
		// the 16 December expiry is over
		assertThat(index.expiries(1, "NFO", "NIFTY")).containsExactly(LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 26));
		assertThat(index.options(1, "NFO", "NIFTY", LocalDate.of(2026, 12, 31)))
				.extracting(Instrument::symbol)
				.containsExactly("NIFTY26D3123900CE", "NIFTY26D3123900PE", "NIFTY26D3124000CE", "NIFTY26D3124000PE",
						"NIFTY26D3124100CE", "NIFTY26D3124100PE", "NIFTY26D3124200CE", "NIFTY26D3124200PE",
						"NIFTY26D3124300CE", "NIFTY26D3124300PE");
		assertThat(index.nearestFuture(1, "MCX", "CRUDEOIL", LocalDate.of(2027, 1, 15)))
				.map(Instrument::symbol).contains("CRUDEOIL27JANFUT");
		assertThatThrownBy(() -> index.options(1, "NFO", "NIFTY", LocalDate.of(2026, 12, 30)))
				.isInstanceOf(MarketDataException.class).hasMessageContaining("no NFO NIFTY options expiring 2026-12-30");
		assertThatThrownBy(() -> index.require(1, "NSE:NOPE")).isInstanceOf(MarketDataException.class)
				.hasMessageContaining("does not list NSE:NOPE");
	}

	@Test
	void aCommodityGoesByItsOwnNameAndStandsForTheContractNextToExpire() {
		String rows = Csv.TEXT + "30000009,9,CRUDEOIL27FEBFUT,CRUDEOIL,0,2027-02-18,0,1,100,FUT,MCX-FUT,MCX\n";
		InstrumentIndex index = index(loader(rows), at("2027-01-19T10:00:00"));
		Instrument crude = index.require(1, "mcx:crudeoil");
		assertThat(crude.isCommodity()).isTrue();
		assertThat(crude.contract()).as("until the evening it expires").isEqualTo("MCX:CRUDEOIL27JANFUT");
		assertThat(crude.token()).isEqualTo(30000001L);
		assertThat(crude.expiry()).isNull();
		assertThat(index.byToken(30000001L)).as("the number stays the contract's").map(Instrument::isFuture).contains(true);
		assertThat(index.listed("NFO:NIFTY")).as("an index has its own instrument").isEmpty();

		InstrumentIndex nextDay = index(loader(rows), at("2027-01-20T10:00:00"));
		assertThat(nextDay.require(1, "MCX:CRUDEOIL").contract()).isEqualTo("MCX:CRUDEOIL27FEBFUT");
	}

	@Test
	void theListIsLoadedOnceADayAfterItIsOut() {
		KiteHttp http = loader(Csv.TEXT);
		AtomicReference<Instant> now = new AtomicReference<>(at("2026-12-23T07:00:00"));
		Clock clock = new MovingClock(now);
		InstrumentIndex index = index(http, clock);
		index.ensure(1);
		index.ensure(1);
		verify(http, times(1)).instruments(any(), any());
		now.set(at("2026-12-23T08:31:00")); // today's list is out
		index.ensure(1);
		index.ensure(1);
		verify(http, times(2)).instruments(any(), any());
		now.set(at("2026-12-24T07:00:00")); // next morning, before the new list: yesterday's is still good
		index.ensure(1);
		verify(http, times(2)).instruments(any(), any());
	}

	@Test
	void aBrokenListKeepsThePreviousOne() {
		KiteHttp http = loader(Csv.TEXT);
		AtomicReference<Instant> now = new AtomicReference<>(at("2026-12-23T09:00:00"));
		InstrumentIndex index = index(http, new MovingClock(now));
		index.ensure(1);
		KiteHttp broken = loader(Csv.HEADER + "\n");
		InstrumentIndex second = new InstrumentIndex(access(), source(broken), settings(), new MovingClock(now));
		assertThatThrownBy(() -> second.ensure(1)).isInstanceOf(MarketDataException.class)
				.hasMessageContaining("looks broken");
		assertThat(index.ensure(1).count()).isEqualTo(21);
	}

	// ---------------------------------------------------------------- helpers

	static InstrumentIndex index(KiteHttp http, Clock clock) {
		return new InstrumentIndex(access(), source(http), settings(), clock);
	}

	static MarketDataProperties.Instruments settings() {
		return new MarketDataProperties.Instruments(LocalTime.of(8, 30), 5, Duration.ofMinutes(5));
	}

	static BrokerAccess access() {
		return new BrokerAccess(KiteFeed.BROKER, true, userId -> Optional.of(new BrokerSession("key", "token")));
	}

	static KiteInstruments source(KiteHttp http) {
		return new KiteInstruments(access(), http);
	}

	static KiteHttp loader(String csv) {
		KiteHttp http = mock(KiteHttp.class);
		doAnswer(inv -> {
			BrokerHttp.BodyReader reader = inv.getArgument(1);
			reader.read(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
			return null;
		}).when(http).instruments(any(), any());
		return http;
	}

	static Instant at(String local) {
		return java.time.LocalDateTime.parse(local).atZone(IST).toInstant();
	}

	static Clock fixed(Instant at) {
		return Clock.fixed(at, IST);
	}

	private static InstrumentIndex index(KiteHttp http, Instant at) {
		return index(http, fixed(at));
	}

	/** A clock the test moves. */
	static final class MovingClock extends Clock {
		private final AtomicReference<Instant> now;

		MovingClock(AtomicReference<Instant> now) {
			this.now = now;
		}

		@Override
		public ZoneId getZone() {
			return IST;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now.get();
		}
	}
}
