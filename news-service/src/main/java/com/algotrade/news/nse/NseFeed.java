package com.algotrade.news.nse;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import com.algotrade.news.config.NewsProperties;
import com.algotrade.news.sources.NewsSource;
import com.algotrade.news.sources.Reading;
import com.algotrade.news.sources.Rss;
import com.algotrade.news.sources.WebReader;
import com.algotrade.news.stories.Topic;

/** One of NSE's feeds about its companies; what an entry means is each feed's own. */
abstract class NseFeed implements NewsSource {

	private final String code;
	private final String publisher;
	private final NewsProperties.File file;
	private final Set<Topic> topics;
	private final Companies companies;
	private final WebReader web;

	NseFeed(String code, NewsProperties.Nse settings, NewsProperties.File file, Set<Topic> topics, Companies companies, WebReader web) {
		this.code = code;
		this.publisher = settings.publisher();
		this.file = file;
		this.topics = topics;
		this.companies = companies;
		this.web = web;
	}

	@Override
	public final String code() {
		return code;
	}

	@Override
	public final String publisher() {
		return publisher;
	}

	@Override
	public final Set<Topic> topics() {
		return topics;
	}

	@Override
	public final Pace pace() {
		return Pace.every(file.every());
	}

	@Override
	public final Reading read(Instant now) {
		companies.refresh(now);
		return reading(Rss.items(web.read(file.url())));
	}

	abstract Reading reading(List<Rss.Item> items);

	final Set<String> symbolsOf(String company) {
		return companies.symbolOf(company).map(Set::of).orElse(Set.of());
	}

	final String symbolOf(String company) {
		return companies.symbolOf(company).orElse(null);
	}
}
