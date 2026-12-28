package com.algotrade.news.nse;

import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.algotrade.news.config.NewsProperties;
import com.algotrade.news.sources.FeedTimes;
import com.algotrade.news.sources.Reading;
import com.algotrade.news.sources.Rss;
import com.algotrade.news.sources.WebReader;
import com.algotrade.news.stories.Story;
import com.algotrade.news.stories.Topic;

/** Financial results as companies file them: which period, not the figures (the feed has none). */
@Component
class NseResults extends NseFeed {

	private final ZoneId zone;

	NseResults(NewsProperties properties, Companies companies, WebReader web) {
		super("nse-results", properties.nse(), properties.nse().results(), Set.of(Topic.COMPANIES), companies, web);
		this.zone = properties.zone();
	}

	@Override
	Reading reading(List<Rss.Item> items) {
		return Reading.ofStories(items.stream().flatMap(this::story).toList());
	}

	private Stream<Story> story(Rss.Item item) {
		Map<String, String> fields = NseText.fields(item.description());
		String period = fields.getOrDefault("RELATING TO", "");
		String ended = fields.getOrDefault("PERIOD ENDED", "");
		if (item.title().isEmpty() || !item.link().startsWith("http")) {
			return Stream.empty();
		}
		String title = item.title() + ": financial results" + (period.isEmpty() ? "" : ", " + period.toLowerCase(Locale.ROOT))
				+ (ended.isEmpty() ? "" : " ended " + ended);
		String summary = Stream.of(fields.get("AUDITED/UNAUDITED"), fields.get("CONSOLIDATED/NON-CONSOLIDATED"))
				.filter(s -> s != null && !s.isEmpty()).collect(Collectors.joining(", "));
		return FeedTimes.read(item.published(), zone).stream().map(at -> new Story(code(), publisher(), Topic.COMPANIES, title,
				summary.isEmpty() ? null : summary, item.link(), symbolsOf(item.title()), at));
	}
}
