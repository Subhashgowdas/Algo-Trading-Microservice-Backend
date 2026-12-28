package com.algotrade.marketdata.options;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Candles;
import com.algotrade.marketdata.candles.HistoricalService;
import com.algotrade.marketdata.candles.Interval;

/** The last close's OI: read once in the background from daily candles, never waited for, retried after a failure. */
class PreviousOiTest {

	final TestClock clock = new TestClock("2026-12-23T10:00:00");
	final HistoricalService history = mock(HistoricalService.class);
	final List<Runnable> queued = new ArrayList<>();
	final PreviousOi previous = new PreviousOi(history, queued::add, clock);

	static Candle day(long time, Long oi) {
		BigDecimal p = BigDecimal.TEN;
		return new Candle(time, p, p, p, p, 100, oi);
	}

	private void answer(String instrument, List<Candle> candles) {
		when(history.candles(anyLong(), eq(instrument), eq(Interval.DAY), any(), any(), eq(false)))
				.thenReturn(new Candles("ZERODHA", instrument, "day", false, candles, false));
	}

	private void runQueued() {
		List<Runnable> now = new ArrayList<>(queued);
		queued.clear();
		now.forEach(Runnable::run);
	}

	@Test
	void theLastCloseIsReadOnceAndThenKnown() {
		answer("NFO:A", List.of(day(1, 500L), day(2, 700L)));
		answer("NFO:NEW", List.of());

		assertThat(previous.of(7, List.of("NFO:A", "NFO:NEW"))).isEmpty(); // never waits
		assertThat(previous.of(7, List.of("NFO:A"))).isEmpty();
		assertThat(queued).hasSize(2); // asked twice, read once
		runQueued();

		assertThat(previous.of(7, List.of("NFO:A", "NFO:NEW"))).containsExactly(java.util.Map.entry("NFO:A", 700L));
		assertThat(queued).isEmpty(); // a contract with no close is known too: not asked again
		verify(history).candles(7, "NFO:A", Interval.DAY, LocalDateTime.parse("2026-12-13T00:00"),
				LocalDateTime.parse("2026-12-23T00:00"), false);
	}

	@Test
	void aFailedReadIsTriedAgainAfterAMinuteAndANewDayReadsAgain() {
		when(history.candles(anyLong(), eq("NFO:A"), eq(Interval.DAY), any(), any(), eq(false)))
				.thenThrow(new MarketDataException(MarketDataException.Reason.NOT_LOGGED_IN, "Log in to Zerodha."))
				.thenReturn(new Candles("ZERODHA", "NFO:A", "day", false, List.of(day(1, 900L)), false));

		previous.of(7, List.of("NFO:A"));
		runQueued();
		previous.of(7, List.of("NFO:A"));
		assertThat(queued).isEmpty();
		clock.advance(Duration.ofSeconds(61));
		previous.of(7, List.of("NFO:A"));
		runQueued();
		assertThat(previous.of(7, List.of("NFO:A"))).containsEntry("NFO:A", 900L);

		clock.set("2026-12-24T09:00:00");
		assertThat(previous.of(7, List.of("NFO:A"))).isEmpty();
		runQueued();
		verify(history, times(3)).candles(anyLong(), eq("NFO:A"), eq(Interval.DAY), any(), any(), eq(false));
	}
}
