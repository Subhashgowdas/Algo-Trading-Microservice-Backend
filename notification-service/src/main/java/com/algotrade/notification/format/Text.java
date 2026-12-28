package com.algotrade.notification.format;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** How figures, dates and codes read in an email: Indian grouping (₹12,34,567.89), and a dash for what is not known. */
public final class Text {

	public static final String NONE = "–";
	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);
	private static final DateTimeFormatter DAY_AND_YEAR = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMM, HH:mm:ss", Locale.ENGLISH);

	private Text() {}

	/** ₹1,234.50, -₹1,234.50 */
	public static String money(BigDecimal amount) {
		return amount == null ? NONE : (amount.signum() < 0 ? "-₹" : "₹") + price(amount.abs());
	}

	/** 1,234.50: a price as the exchange quotes it; that of an index is in points. */
	public static String price(BigDecimal price) {
		String[] parts = price.setScale(2, RoundingMode.HALF_UP).toPlainString().split("\\.");
		return grouped(parts[0]) + "." + parts[1];
	}

	/** +₹1,234.50 for a gain. */
	public static String change(BigDecimal amount) {
		return (amount != null && amount.signum() > 0 ? "+" : "") + money(amount);
	}

	/** 12.5 % */
	public static String percent(BigDecimal value) {
		return value == null ? NONE : (value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString()) + " %";
	}

	public static String percentChange(BigDecimal value) {
		return (value != null && value.signum() > 0 ? "+" : "") + percent(value);
	}

	/** Thu 24 Dec 2026, or Fri 18 Dec – Thu 24 Dec 2026 */
	public static String days(LocalDate from, LocalDate to) {
		String last = DAY_AND_YEAR.format(to);
		return from.equals(to) ? last
				: (from.getYear() == to.getYear() ? DAY : DAY_AND_YEAR).format(from) + " – " + last;
	}

	public static String time(Instant at, ZoneId zone) {
		return TIME.format(at.atZone(zone));
	}

	/** GTT_ORDER_REFUSED as "GTT order refused", STOP_LOSS as "Stop loss". */
	public static String words(String code) {
		if (code == null || code.isBlank()) {
			return NONE;
		}
		String words = code.toLowerCase(Locale.ROOT).replace('_', ' ');
		return words.startsWith("gtt") ? "GTT" + words.substring(3)
				: Character.toUpperCase(words.charAt(0)) + words.substring(1);
	}

	/** 1234567 as 12,34,567: three digits, then pairs. */
	private static String grouped(String digits) {
		StringBuilder text = new StringBuilder(digits);
		for (int at = digits.length() - 3; at > 0; at -= 2) {
			text.insert(at, ',');
		}
		return text.toString();
	}
}
