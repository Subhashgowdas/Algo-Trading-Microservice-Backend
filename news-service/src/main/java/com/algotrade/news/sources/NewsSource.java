package com.algotrade.news.sources;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.Set;

import com.algotrade.news.stories.Topic;

/** One place news comes from. Everything particular to it (its address, format and limits) stays behind this. */
public interface NewsSource {

	/** Its name in the settings, the database and the API. */
	String code();

	/** Who publishes it, for the screen. */
	String publisher();

	/** The topics its stories are filed under; empty when it only fills the calendar. */
	Set<Topic> topics();

	Pace pace();

	/** What it has now; entries kept before are recognised later. @throws SourceException when it cannot be read */
	Reading read(Instant now);

	/**
	 * How often it may be read.
	 *
	 * @param perDay reads in a day at most; 0: no limit
	 * @param from   read from this time of day until {@code until} only; both null: at any time
	 */
	record Pace(Duration every, int perDay, LocalTime from, LocalTime until) {

		public static Pace every(Duration every) {
			return new Pace(every, 0, null, null);
		}

		boolean opens(LocalTime time) {
			return from == null || until == null || !time.isBefore(from) && time.isBefore(until);
		}
	}
}
