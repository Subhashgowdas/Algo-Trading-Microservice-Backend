package com.algotrade.news.sources;

import java.util.List;

import com.algotrade.news.events.MarketEvent;
import com.algotrade.news.stories.Story;

/** What one reading of a source gave. */
public record Reading(List<Story> stories, List<MarketEvent> events) {

	public static Reading ofStories(List<Story> stories) {
		return new Reading(stories, List.of());
	}

	public static Reading ofEvents(List<MarketEvent> events) {
		return new Reading(List.of(), events);
	}
}
