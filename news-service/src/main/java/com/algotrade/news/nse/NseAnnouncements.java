package com.algotrade.news.nse;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.algotrade.news.config.NewsProperties;
import com.algotrade.news.sources.FeedTimes;
import com.algotrade.news.sources.Reading;
import com.algotrade.news.sources.Rss;
import com.algotrade.news.sources.WebReader;
import com.algotrade.news.stories.Story;
import com.algotrade.news.stories.Topic;

/** What companies tell the exchange, without the filings that are pure routine. */
@Component
class NseAnnouncements extends NseFeed {

	/** The same filing again, for machines. */
	private static final String MACHINE_COPY = "XBRL";

	/** Subjects that name nothing: what the company wrote is the headline then. */
	private static final Set<String> NAMELESS = Set.of("Updates", "General Updates");
	/** How the exchange begins most of its texts. */
	private static final String OPENING = "^.{0,200}? has informed the Exchange (?:regarding|about|that) ";

	private final List<String> skipSubjects;
	private final ZoneId zone;

	NseAnnouncements(NewsProperties properties, Companies companies, WebReader web) {
		super("nse-announcements", properties.nse(), properties.nse().announcements(), Set.of(Topic.COMPANIES), companies, web);
		this.skipSubjects = properties.nse().skipSubjects();
		this.zone = properties.zone();
	}

	@Override
	Reading reading(List<Rss.Item> items) {
		return Reading.ofStories(items.stream().flatMap(this::story).toList());
	}

	private Stream<Story> story(Rss.Item item) {
		Map<String, String> fields = NseText.fields(item.description());
		String subject = fields.getOrDefault("SUBJECT", "");
		if (subject.isEmpty() || subject.endsWith(MACHINE_COPY) || !item.link().startsWith("http")
				|| skipSubjects.stream().anyMatch(s -> subject.regionMatches(true, 0, s, 0, s.length()))) {
			return Stream.empty();
		}
		String summary = fields.getOrDefault("", "");
		String said = summary.replaceFirst(OPENING, "").replaceAll("^'|[.']+$", "");
		String title = item.title() + ": " + (NAMELESS.contains(subject) && !said.isEmpty() ? said : withoutClause(subject));
		return FeedTimes.read(item.published(), zone).stream().map(at -> new Story(code(), publisher(), Topic.COMPANIES, title,
				summary.isEmpty() ? null : summary, item.link(), symbolsOf(item.title()), at));
	}

	/** "Awarding of order(s)/contract(s)-(Sub-para 4-Para B)" without the clause of the rule book. */
	private static String withoutClause(String subject) {
		return subject.replaceAll("\\s*-?\\s*\\(Sub-para[^)]*\\)", "").strip();
	}
}
