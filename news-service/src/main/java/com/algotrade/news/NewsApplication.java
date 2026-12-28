package com.algotrade.news;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Market news and the calendar of corporate actions, read from free public sources (NSE, RBI, SEBI and,
 * with a key, Marketaux). Trading does not depend on it: while it is down only the news is missing.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class NewsApplication {

	public static void main(String[] args) {
		SpringApplication.run(NewsApplication.class, args);
	}
}
