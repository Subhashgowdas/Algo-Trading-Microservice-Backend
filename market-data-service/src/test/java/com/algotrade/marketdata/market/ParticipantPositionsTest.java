package com.algotrade.marketdata.market;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.config.MarketDataProperties;

/** The last two trading days published, looked for back from today and each read once. */
class ParticipantPositionsTest {

	final TestClock clock = new TestClock("2026-12-27T11:00:00"); // a Sunday; Friday was a holiday
	final Set<LocalDate> published = new HashSet<>(Set.of(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 23), LocalDate.of(2026, 12, 22)));
	final List<LocalDate> asked = new ArrayList<>();
	boolean down;
	final ParticipantPositions positions = new ParticipantPositions(day -> {
		asked.add(day);
		if (down) {
			throw new IllegalStateException("no answer");
		}
		return published.contains(day) ? Optional.of(new Participants(day, List.of())) : Optional.empty();
	}, new MarketDataProperties.Market("", Duration.ofSeconds(15), 10, "", Duration.ofMinutes(30)), clock);

	@Test
	void theLastTwoTradingDaysAreFoundOverAHoliday() {
		assertThat(positions.latest()).extracting(Participants::date).containsExactly(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 23));
		positions.latest();
		assertThat(asked).hasSize(5);
	}

	@Test
	void aNewDayTakesTheFirstPlaceAndKnownDaysAreNotReadAgain() {
		positions.latest();
		published.add(LocalDate.of(2026, 12, 28));
		clock.set("2026-12-28T20:00:00");
		asked.clear();
		assertThat(positions.latest()).extracting(Participants::date).containsExactly(LocalDate.of(2026, 12, 28), LocalDate.of(2026, 12, 24));
		assertThat(asked).doesNotContain(LocalDate.of(2026, 12, 24));
	}

	@Test
	void whatIsKnownIsShownWhileTheExchangeIsAway() {
		positions.latest();
		down = true;
		clock.advance(Duration.ofMinutes(31));
		assertThat(positions.latest()).hasSize(2);
	}
}
