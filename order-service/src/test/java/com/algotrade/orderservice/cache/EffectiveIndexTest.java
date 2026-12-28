package com.algotrade.orderservice.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.api.Test;

/** What is in force at a time: the latest value that started by then, per key; a tie goes to the later one. */
class EffectiveIndexTest {

	private record Rate(long id, String key, Instant from, String value) {}

	private static final Instant JAN = Instant.parse("2026-01-01T00:00:00Z");
	private static final Instant APR = Instant.parse("2026-04-01T00:00:00Z");

	private static EffectiveIndex<String, Rate> index(Rate... rates) {
		return EffectiveIndex.of(List.of(rates), Rate::key, Rate::from, Comparator.comparingLong(Rate::id));
	}

	@Test
	void theLatestStartedByThenIsInForce() {
		EffectiveIndex<String, Rate> index = index(new Rate(1, "STT", JAN, "0.025"), new Rate(2, "STT", APR, "0.03"),
				new Rate(3, "GST", JAN, "18"));

		assertThat(index.at("STT", JAN.minusSeconds(1))).isEmpty();
		assertThat(index.at("STT", JAN)).map(Rate::value).hasValue("0.025");
		assertThat(index.at("STT", APR.minusSeconds(1))).map(Rate::value).hasValue("0.025");
		assertThat(index.at("STT", APR)).map(Rate::value).hasValue("0.03");
		assertThat(index.at("GST", APR)).map(Rate::value).hasValue("18");
		assertThat(index.at("SEBI", APR)).isEmpty();
		assertThat(index.size()).isEqualTo(2);
	}

	@Test
	void ofTwoWithTheSameStartTheOneAddedLastWins() {
		assertThat(index(new Rate(7, "STT", JAN, "added last"), new Rate(4, "STT", JAN, "added first")).at("STT", APR))
				.map(Rate::value).hasValue("added last");
	}

	@Test
	void emptyHasNothing() {
		assertThat(EffectiveIndex.<String, Rate>empty().at("STT", APR)).isEmpty();
		assertThat(index().size()).isZero();
	}
}
