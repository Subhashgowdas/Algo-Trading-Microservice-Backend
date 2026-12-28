package com.algotrade.notification.reports;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;

import com.algotrade.notification.config.NotificationProperties.Schedule;

/** How much time an audit covers, and the template it is sent with. */
public enum Period {

	DAILY("Daily", 1, "DAILY_AUDIT"), WEEKLY("Weekly", 7, "WEEKLY_AUDIT");

	private final String label;
	private final int days;
	private final String template;

	Period(String label, int days, String template) {
		this.label = label;
		this.days = days;
		this.template = template;
	}

	public String label() {
		return label;
	}

	public String template() {
		return template;
	}

	/** The first day of the period that ends on {@code to}. */
	LocalDate from(LocalDate to) {
		return to.minusDays(days - 1L);
	}

	/** The last day of the period before the one that ends on {@code to}. */
	LocalDate before(LocalDate to) {
		return to.minusDays(days);
	}

	/** The last day of the latest period whose report is due: a report is about the days before the one it is sent on. */
	static LocalDate due(Schedule schedule, LocalDateTime now) {
		LocalDate sentOn = now.toLocalTime().isBefore(schedule.at()) ? now.toLocalDate().minusDays(1) : now.toLocalDate();
		if (schedule.day() != null) {
			sentOn = sentOn.with(TemporalAdjusters.previousOrSame(schedule.day()));
		}
		return sentOn.minusDays(1);
	}
}
