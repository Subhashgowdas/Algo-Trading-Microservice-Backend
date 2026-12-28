package com.algotrade.news.marketaux;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.news.config.NewsProperties;
import com.algotrade.news.nse.Companies;
import com.algotrade.news.sources.WebReader;

import tools.jackson.databind.json.JsonMapper;

/** Marketaux is a source only when there is a key for it. */
@Configuration
class MarketauxConfig {

	@Bean
	@ConditionalOnExpression("!'${app.marketaux.token:}'.isBlank()")
	MarketauxSource marketaux(NewsProperties properties, WebReader web, Companies companies, JsonMapper json) {
		return new MarketauxSource(properties, web, companies, json);
	}
}
