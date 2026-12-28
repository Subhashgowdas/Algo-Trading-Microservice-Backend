package com.algotrade.news.nse;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** How NSE writes its feeds: descriptions of named fields, {@code SERIES:EQ |PURPOSE:BONUS 2:1 |FACE VALUE:2}, and days as 29-Dec-2026. */
final class NseText {

	private static final Pattern DAY = Pattern.compile("\\d{1,2}-[A-Za-z]{3}-\\d{4}");
	private static final DateTimeFormatter DAY_FORMAT = new DateTimeFormatterBuilder().parseCaseInsensitive()
			.appendPattern("d-MMM-yyyy").toFormatter(Locale.ENGLISH);

	private NseText() {}

	/** The fields by name in capitals; text before the first field is under the empty name. */
	static Map<String, String> fields(String description) {
		Map<String, String> fields = new LinkedHashMap<>();
		for (String part : description.split("\\|")) {
			int colon = part.indexOf(':');
			boolean named = colon > 0 && part.substring(0, colon).equals(part.substring(0, colon).toUpperCase(Locale.ROOT));
			fields.putIfAbsent(named ? part.substring(0, colon).strip() : "", (named ? part.substring(colon + 1) : part).strip());
		}
		return fields;
	}

	/** The first day in the text. */
	static Optional<LocalDate> day(String text) {
		Matcher day = DAY.matcher(text);
		try {
			return day.find() ? Optional.of(LocalDate.parse(day.group(), DAY_FORMAT)) : Optional.empty();
		} catch (DateTimeParseException e) {
			return Optional.empty();
		}
	}

	/** "INTERIM DIVIDEND - RS 8.50 PER SHARE" as a sentence: "Interim dividend - Rs 8.50 per share". */
	static String sentence(String capitals) {
		if (!capitals.equals(capitals.toUpperCase(Locale.ROOT)) || capitals.isEmpty()) {
			return capitals;
		}
		String lower = capitals.toLowerCase(Locale.ROOT).replaceAll("\\brs\\b", "Rs").replaceAll("\\bre\\b", "Re")
				.replaceAll("\\bagm\\b", "AGM").replaceAll("\\begm\\b", "EGM");
		return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
	}
}
