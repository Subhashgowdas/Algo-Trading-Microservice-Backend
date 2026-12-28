package com.algotrade.orderservice.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.support.MutableClock;

/** Kept for its time; a load that began before an invalidation is answered but not kept. */
class TtlCacheTest {

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-25T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final TtlCache<String, Integer> cache = new TtlCache<>(Duration.ofSeconds(2), 10, clock);
	private final AtomicInteger loads = new AtomicInteger();

	@Test
	void keptUntilItExpires() {
		assertThat(cache.get("funds", k -> loads.incrementAndGet())).isEqualTo(1);
		assertThat(cache.get("funds", k -> loads.incrementAndGet())).isEqualTo(1);
		clock.advance(Duration.ofSeconds(2));
		assertThat(cache.get("funds", k -> loads.incrementAndGet())).isEqualTo(2);
	}

	@Test
	void aLoadOverlappingAnInvalidationIsNotKept() {
		assertThat(cache.get("funds", k -> {
			cache.invalidate("funds"); // the data changed while it was being read
			return loads.incrementAndGet();
		})).isEqualTo(1);
		assertThat(cache.peek("funds")).isEmpty();

		cache.get("rates", k -> {
			cache.invalidateAll();
			return loads.incrementAndGet();
		});
		assertThat(cache.peek("rates")).isEmpty();
		assertThat(cache.get("rates", k -> loads.incrementAndGet())).isEqualTo(3);
		assertThat(cache.peek("rates")).hasValue(3);
	}

	@Test
	void invalidateAllEmptiesIt() {
		cache.put("a", 1);
		cache.put("b", 2);
		cache.invalidateAll();
		assertThat(cache.size()).isZero();
	}

	@Test
	void aFullCacheDropsWhatExpiredFirst() {
		TtlCache<Integer, Integer> small = new TtlCache<>(Duration.ofSeconds(2), 2, clock);
		small.put(1, 1);
		clock.advance(Duration.ofSeconds(1));
		small.put(2, 2);
		clock.advance(Duration.ofSeconds(1)); // 1 has expired, 2 has not
		small.put(3, 3);
		assertThat(small.peek(2)).hasValue(2);
		assertThat(small.peek(3)).hasValue(3);
		assertThat(small.size()).isEqualTo(2);
	}
}
