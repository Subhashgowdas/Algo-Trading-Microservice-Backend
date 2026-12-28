package com.algotrade.marketdata.ticker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.broker.MarketDataException.Reason;
import com.algotrade.marketdata.candles.Sessions;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.port.QuoteSource;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;

/** Prices beyond what a broker's socket takes keep moving, a request at a time. */
class OverflowReaderTest {

	final TestClock clock = new TestClock("2026-12-23T10:00:00");
	final Ticker ticker = mock(Ticker.class);
	final InstrumentCatalog index = mock(InstrumentCatalog.class);
	final TickBook book = new TickBook();
	final List<List<Long>> asked = new ArrayList<>();
	boolean refused;
	final QuoteSource source = new QuoteSource() {
		@Override
		public int perRequest() {
			return 2;
		}

		@Override
		public List<Tick> quotes(long userId, List<Instrument> instruments) {
			asked.add(instruments.stream().map(Instrument::token).toList());
			if (refused) {
				throw new MarketDataException(Reason.RATE_LIMITED, "too many");
			}
			return instruments.stream().map(i -> new Tick(i.token(), BigDecimal.TEN, null, null, null, null, null, null, null, null, null,
					null, null, null, null, null, null, null, Mode.QUOTE, Tick.REST, clock.instant())).toList();
		}
	};
	final OverflowReader reader = new OverflowReader(ticker, source, index,
			new Sessions(Map.of("NSE", LocalTime.of(9, 15)), Map.of("NSE", LocalTime.of(15, 40)), Map.of(), TestClock.IST), book,
			Duration.ofSeconds(5), Runnable::run, clock);

	@BeforeEach
	void setUp() {
		when(index.byToken(anyLong())).thenAnswer(c -> Optional.of(new Instrument(c.getArgument(0), "NSE", "S" + c.getArgument(0), "S",
				Instrument.SHARE, "NSE", null, null, new BigDecimal("0.05"), 1)));
		when(ticker.left()).thenReturn(Map.of(7L, Map.of(1L, Mode.QUOTE, 2L, Mode.QUOTE, 3L, Mode.QUOTE)));
	}

	@Test
	void theOnesReadLongestAgoComeNext() {
		reader.tick();
		reader.tick(); // not five seconds yet
		assertThat(asked).hasSize(1);
		clock.advance(Duration.ofSeconds(5));
		reader.tick();
		assertThat(asked.get(1)).hasSize(2).anyMatch(token -> !asked.getFirst().contains(token));
		assertThat(book.get(1)).isPresent();
		assertThat(book.get(2)).isPresent();
		assertThat(book.get(3)).get().extracting(e -> e.tick().source()).isEqualTo(Tick.REST);
	}

	@Test
	void nothingIsAskedWhileTheMarketIsClosed() {
		clock.set("2026-12-23T18:00:00");
		reader.tick();
		assertThat(asked).isEmpty();
	}

	@Test
	void aRefusalIsNotTheEnd() {
		refused = true;
		reader.tick();
		refused = false;
		clock.advance(Duration.ofSeconds(5));
		reader.tick();
		assertThat(asked).hasSize(2);
		assertThat(book.get(asked.get(1).getFirst())).isPresent();
	}
}
