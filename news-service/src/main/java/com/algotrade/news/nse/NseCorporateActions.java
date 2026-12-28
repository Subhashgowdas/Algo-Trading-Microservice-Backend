package com.algotrade.news.nse;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.algotrade.news.config.NewsProperties;
import com.algotrade.news.events.EventKind;
import com.algotrade.news.events.MarketEvent;
import com.algotrade.news.sources.Reading;
import com.algotrade.news.sources.Rss;
import com.algotrade.news.sources.WebReader;

/** Dividends, splits, bonus and rights issues, on the day the share trades without them. */
@Component
class NseCorporateActions extends NseFeed {

	/** "Can Fin Homes Limited - Ex-Date: 29-Dec-2026" */
	private static final String EX_DATE = " - Ex-Date:";

	NseCorporateActions(NewsProperties properties, Companies companies, WebReader web) {
		super("nse-corporate-actions", properties.nse(), properties.nse().corporateActions(), Set.of(), companies, web);
	}

	@Override
	Reading reading(List<Rss.Item> items) {
		return Reading.ofEvents(items.stream().flatMap(this::event).toList());
	}

	private Stream<MarketEvent> event(Rss.Item item) {
		int at = item.title().indexOf(EX_DATE);
		if (at < 0) {
			return Stream.empty();
		}
		String company = item.title().substring(0, at).strip();
		String purpose = NseText.fields(item.description()).getOrDefault("PURPOSE", "");
		return NseText.day(item.title().substring(at)).stream().map(day -> new MarketEvent(code(),
				EventKind.ofAction(purpose), day, company, symbolOf(company), NseText.sentence(purpose)));
	}
}
