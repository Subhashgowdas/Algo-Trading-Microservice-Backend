package com.algotrade.news.nse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.algotrade.news.NewsTest;
import com.algotrade.news.events.EventKind;
import com.algotrade.news.events.MarketEvent;
import com.algotrade.news.sources.Rss;

/** The entries are the exchange's own of 26 December 2026. */
class NseBoardMeetingsTest extends NewsTest {

	@Autowired private NseBoardMeetings meetings;

	@Test
	void aMeetingAnnouncedTwiceIsOneEvent() {
		List<MarketEvent> events = meetings.reading(List.of(
				item("Can Fin Homes Limited", "Can Fin Homes Limited has informed the Exchange about Board Meeting to be held on 30-Dec-2026 to "
						+ "inter-alia consider and approve the Unaudited Financial results of the Company . |Meeting Date: 30-Dec-2026"),
				item("Can Fin Homes Limited", "CANFINHOME : 30-Dec-2026 :  The Company has informed the Exchange that a Board meeting to be held on "
						+ "December 26, 2026 has been re-scheduled, To consider and approve the financial results |Meeting Date: 30-Dec-2026"),
				item("Infosys Limited", "Infosys Limited has informed the Exchange about Board Meeting to consider Fund raising |Meeting Date: 15-Jan-2027"),
				item("No Day Limited", "Board Meeting"))).events();

		assertThat(events.stream().distinct()).extracting(MarketEvent::symbol, MarketEvent::date, MarketEvent::kind).containsExactly(
				tuple("CANFINHOME", LocalDate.of(2026, 12, 30), EventKind.RESULTS), tuple("INFY", LocalDate.of(2027, 1, 15), EventKind.BOARD_MEETING));
	}

	private static Rss.Item item(String company, String description) {
		return new Rss.Item(company, "", description, "26-Dec-2026 17:43:05");
	}
}
