package com.algotrade.news.sources;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FeedTimesTest {

	private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			Sat, 26 Dec 2026 17:32:16 +0530 | 2026-12-26T12:02:16Z
			Sat, 26 Dec 2026 12:00:00 GMT   | 2026-12-26T12:00:00Z
			Fri, 11 Dec 2026 11:00:00       | 2026-12-11T05:30:00Z
			24 Dec, 2026 +0530              | 2026-12-23T18:30:00Z
			26-Dec-2026 17:32:10            | 2026-12-26T12:02:10Z
			1-JAN-2027 09:05                | 2027-01-01T03:35:00Z
			""")
	void readsWhatFeedsWrite(String text, Instant time) {
		assertThat(FeedTimes.read(text, INDIA)).contains(time);
	}

	@Test
	void whatIsNoTimeIsNone() {
		assertThat(FeedTimes.read("", INDIA)).isEmpty();
		assertThat(FeedTimes.read("yesterday", INDIA)).isEmpty();
		assertThat(FeedTimes.read("31-Feb", INDIA)).isEmpty();
	}
}
