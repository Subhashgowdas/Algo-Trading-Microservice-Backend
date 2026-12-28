package com.algotrade.news.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import com.algotrade.news.config.NewsProperties.Feed;
import com.algotrade.news.stories.Topic;

/** The feeds of application.yaml, as they are shipped. */
class FeedsInUseTest {

	@Test
	void everyTopicOfTheWebAppHasAFreeSource() throws Exception {
		assertThat(shipped(true).feedsInUse()).extracting(Feed::topic)
				.contains(Topic.BUSINESS, Topic.ECONOMY, Topic.GLOBAL, Topic.COMMODITIES, Topic.POLICY);
	}

	@Test
	void aBusinessReadsOnlyWhatItMay() throws Exception {
		NewsProperties business = shipped(false);

		assertThat(business.feedsInUse()).isNotEmpty().noneMatch(Feed::personalUseOnly)
				.hasSizeLessThan(business.feeds().size());
		assertThat(business.feedsInUse()).extracting(Feed::publisher).contains("Reserve Bank of India", "SEBI", "US Federal Reserve");
	}

	private static NewsProperties shipped(boolean personalUse) throws Exception {
		StandardEnvironment environment = new StandardEnvironment();
		new YamlPropertySourceLoader().load("shipped", new ClassPathResource("application.yaml"))
				.forEach(environment.getPropertySources()::addLast);
		environment.getPropertySources().addFirst(new MapPropertySource("test",
				Map.of("app.personal-use", String.valueOf(personalUse))));
		return Binder.get(environment).bindOrCreate("app", NewsProperties.class);
	}
}
