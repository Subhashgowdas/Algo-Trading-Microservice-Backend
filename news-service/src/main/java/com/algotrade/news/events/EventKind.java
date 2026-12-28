package com.algotrade.news.events;

import java.util.Locale;

/** What happens to a share on a day of the calendar. */
public enum EventKind {
	DIVIDEND("DIVIDEND"), SPLIT("SPLIT", "SUB-DIVISION"), BONUS("BONUS"), RIGHTS("RIGHTS"), BUYBACK("BUYBACK", "BUY BACK", "BUY-BACK"),
	/** A board meets to approve results. */
	RESULTS, BOARD_MEETING, OTHER;

	private final String[] words;

	EventKind(String... words) {
		this.words = words;
	}

	/** What a corporate action is, from its purpose as the exchange writes it. */
	public static EventKind ofAction(String purpose) {
		String text = purpose.toUpperCase(Locale.ROOT);
		for (EventKind kind : values()) {
			for (String word : kind.words) {
				if (text.contains(word)) {
					return kind;
				}
			}
		}
		return OTHER;
	}
}
