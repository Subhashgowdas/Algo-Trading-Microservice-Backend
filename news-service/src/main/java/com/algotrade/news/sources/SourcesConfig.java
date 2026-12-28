package com.algotrade.news.sources;

import java.util.List;
import java.util.stream.Stream;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.news.config.NewsProperties;

/** Every source: the ones with a class of their own (Spring beans) and the plain feeds of the settings. */
@Configuration
class SourcesConfig {

	@Bean
	NewsSources newsSources(List<NewsSource> own, NewsProperties properties, WebReader web) {
		Stream<NewsSource> feeds = properties.feedsInUse().stream().map(f -> new RssSource(f, web, properties.zone()));
		return new NewsSources(Stream.concat(own.stream(), feeds).toList());
	}
}
