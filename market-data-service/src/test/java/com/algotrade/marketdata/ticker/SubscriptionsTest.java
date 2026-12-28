package com.algotrade.marketdata.ticker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.ticks.Mode;

/** What each user wants streamed, from open streams and recent reads. */
class SubscriptionsTest {

	final TestClock clock = new TestClock("2026-12-23T10:00:00");
	final Subscriptions subs = new Subscriptions(Duration.ofSeconds(30), clock);

	@Test
	void theUnionIsWantedInTheFullestModeAsked() {
		subs.open(1, Map.of(10L, Mode.LTP, 11L, Mode.QUOTE));
		subs.open(1, Map.of(10L, Mode.FULL));
		subs.open(2, Map.of(10L, Mode.QUOTE));
		assertThat(subs.desired().get(1L)).containsExactlyInAnyOrderEntriesOf(Map.of(10L, Mode.FULL, 11L, Mode.QUOTE));
		assertThat(subs.desired().get(2L)).containsExactlyEntriesOf(Map.of(10L, Mode.QUOTE));
		assertThat(subs.openStreams(1)).isEqualTo(2);
	}

	@Test
	void aClosedStreamLingersThenGoes() {
		String id = subs.open(1, Map.of(10L, Mode.QUOTE));
		subs.close(id);
		assertThat(subs.openStreams(1)).isZero();
		clock.advance(Duration.ofSeconds(29));
		assertThat(subs.desired()).containsKey(1L);
		clock.advance(Duration.ofSeconds(2));
		assertThat(subs.desired()).isEmpty();
	}

	@Test
	void readsAddUpAndLingerFromTheLastOne() {
		subs.touch(1, Map.of(10L, Mode.QUOTE));
		clock.advance(Duration.ofSeconds(20));
		subs.touch(1, Map.of(11L, Mode.FULL));
		assertThat(subs.desired().get(1L)).containsOnlyKeys(10L, 11L);
		clock.advance(Duration.ofSeconds(25)); // 45 s after the first read, 25 s after the last
		assertThat(subs.desired().get(1L)).containsOnlyKeys(10L, 11L);
		clock.advance(Duration.ofSeconds(10));
		assertThat(subs.desired()).isEmpty();
	}

	@Test
	void aStreamCanMoveToOtherInstruments() {
		String id = subs.open(1, Map.of(10L, Mode.FULL));
		subs.update(id, Map.of(12L, Mode.FULL));
		assertThat(subs.desired().get(1L)).containsOnlyKeys(12L);
	}
}
