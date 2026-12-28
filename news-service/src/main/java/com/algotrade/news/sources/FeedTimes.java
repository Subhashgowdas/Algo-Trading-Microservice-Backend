package com.algotrade.news.sources;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAccessor;
import java.util.Locale;
import java.util.Optional;

/**
 * The time of a feed's entry. RSS asks for one format; feeds write others: {@code Fri, 11 Dec 2026 11:00:00} (RBI),
 * {@code 24 Dec, 2026 +0530} (SEBI), {@code 26-Dec-2026 17:32:10} (NSE).
 */
public final class FeedTimes {

	private static final DateTimeFormatter ANY = new DateTimeFormatterBuilder().parseCaseInsensitive()
			.appendPattern("[EEE, ][d MMM yyyy][d-MMM-yyyy][d MMM, yyyy][ HH:mm:ss][ HH:mm][ Z][ zzz]").toFormatter(Locale.ENGLISH);

	private FeedTimes() {}

	/** @param zone what a time without one is in; a day alone is taken as its start */
	public static Optional<Instant> read(String text, ZoneId zone) {
		try {
			TemporalAccessor time = ANY.parseBest(text.strip(), ZonedDateTime::from, LocalDateTime::from, LocalDate::from);
			return Optional.of(switch (time) {
				case ZonedDateTime zoned -> zoned.toInstant();
				case LocalDateTime local -> local.atZone(zone).toInstant();
				default -> LocalDate.from(time).atStartOfDay(zone).toInstant();
			});
		} catch (DateTimeParseException e) {
			return Optional.empty();
		}
	}
}
