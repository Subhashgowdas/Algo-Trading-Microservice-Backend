package com.algotrade.notification.reports;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.algotrade.notification.config.NotificationProperties.Schedule;

/** Which days a report that is due is about. 2026-12-25 is a Friday. */
class PeriodTest {

	@ParameterizedTest
	@CsvSource({ "2026-12-25T07:29, 2026-12-23", "2026-12-25T07:30, 2026-12-24", "2026-12-25T23:59, 2026-12-24" })
	void theDailyOneIsAboutTheDayBefore(LocalDateTime now, LocalDate day) {
		Schedule schedule = new Schedule(true, LocalTime.of(7, 30), null);
		assertThat(Period.due(schedule, now)).isEqualTo(day);
		assertThat(Period.DAILY.from(day)).isEqualTo(day);
		assertThat(Period.DAILY.before(day)).isEqualTo(day.minusDays(1));
	}

	@ParameterizedTest
	@CsvSource({ "2026-12-25T12:00, 2026-12-18", "2026-12-26T07:59, 2026-12-18", "2026-12-26T08:00, 2026-12-25",
			"2026-12-31T08:00, 2026-12-25" })
	void theWeeklyOneIsAboutTheSevenDaysThatEndedTheDayBefore(LocalDateTime now, LocalDate lastDay) {
		Schedule schedule = new Schedule(true, LocalTime.of(8, 0), DayOfWeek.SATURDAY);
		assertThat(Period.due(schedule, now)).isEqualTo(lastDay);
		assertThat(Period.WEEKLY.from(lastDay)).isEqualTo(lastDay.minusDays(6));
		assertThat(Period.WEEKLY.before(lastDay)).isEqualTo(lastDay.minusDays(7));
	}
}
