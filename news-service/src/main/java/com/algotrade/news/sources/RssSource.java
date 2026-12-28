package com.algotrade.news.sources;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import com.algotrade.news.config.NewsProperties.Feed;
import com.algotrade.news.stories.Story;
import com.algotrade.news.stories.Topic;

/** A feed that is nothing but headlines: the regulators' feeds, and any other added in the settings. */
class RssSource implements NewsSource {

	private final Feed feed;
	private final WebReader web;
	private final ZoneId zone;

	RssSource(Feed feed, WebReader web, ZoneId zone) {
		this.feed = feed;
		this.web = web;
		this.zone = zone;
	}

	@Override
	public String code() {
		return feed.code();
	}

	@Override
	public String publisher() {
		return feed.publisher();
	}

	@Override
	public Set<Topic> topics() {
		return Set.of(feed.topic());
	}

	@Override
	public Pace pace() {
		return Pace.every(feed.every());
	}

	@Override
	public Reading read(Instant now) {
		List<Story> stories = Rss.items(web.read(feed.url())).stream()
				.filter(i -> !i.title().isEmpty() && i.link().startsWith("http"))
				.filter(i -> feed.skipLinks().stream().noneMatch(i.link()::contains))
				.filter(i -> feed.skipTitles().stream().noneMatch(i.title()::startsWith))
				.flatMap(this::story).toList();
		return Reading.ofStories(stories);
	}

	/** The descriptions of these feeds are the headline again or the whole document: neither is kept. */
	private Stream<Story> story(Rss.Item item) {
		String title = item.title().replaceAll("\\s+-$", "");
		return FeedTimes.read(item.published(), zone).stream()
				.map(at -> new Story(feed.code(), feed.publisher(), feed.topic(), title, null, item.link(), Set.of(), at));
	}
}
