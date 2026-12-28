package com.algotrade.news.nse;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.algotrade.news.config.NewsProperties;
import com.algotrade.news.events.EventKind;
import com.algotrade.news.events.MarketEvent;
import com.algotrade.news.sources.Reading;
import com.algotrade.news.sources.Rss;
import com.algotrade.news.sources.WebReader;

/** Board meetings announced ahead, most of them to approve results: "... |Meeting Date: 30-Dec-2026". */
@Component
class NseBoardMeetings extends NseFeed {

	private static final Logger log = LoggerFactory.getLogger(NseBoardMeetings.class);
	private static final String MEETING_DATE = "|Meeting Date:";

	NseBoardMeetings(NewsProperties properties, Companies companies, WebReader web) {
		super("nse-board-meetings", properties.nse(), properties.nse().boardMeetings(), Set.of(), companies, web);
	}

	@Override
	Reading reading(List<Rss.Item> items) {
		List<MarketEvent> events = items.stream().flatMap(this::event).toList();
		if (events.size() < items.size()) {
			log.warn("{} of {} board meetings have no day that could be read", items.size() - events.size(), items.size());
		}
		return Reading.ofEvents(events);
	}

	/** One a day for a company: a meeting is often announced twice, for people and for machines, in other words. */
	private Stream<MarketEvent> event(Rss.Item item) {
		int at = item.description().lastIndexOf(MEETING_DATE);
		String about = at < 0 ? "" : item.description().substring(0, at).toLowerCase(Locale.ROOT);
		boolean results = about.contains("result");
		return at < 0 ? Stream.empty() : NseText.day(item.description().substring(at)).stream()
				.map(day -> new MarketEvent(code(), results ? EventKind.RESULTS : EventKind.BOARD_MEETING, day, item.title(),
						symbolOf(item.title()), results ? "Board meets to approve financial results" : "Board meeting"));
	}
}
