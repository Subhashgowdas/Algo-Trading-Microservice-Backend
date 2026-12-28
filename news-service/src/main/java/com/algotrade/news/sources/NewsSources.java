package com.algotrade.news.sources;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The sources that are read, each with a code of its own. */
public record NewsSources(List<NewsSource> all) {

	public NewsSources {
		Set<String> codes = new HashSet<>();
		for (NewsSource source : all) {
			if (!codes.add(source.code())) {
				throw new IllegalArgumentException("Two news sources are called " + source.code());
			}
		}
	}
}
