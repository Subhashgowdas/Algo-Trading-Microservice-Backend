package com.algotrade.notification.reports;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.algotrade.notification.clients.TradingMode;
import com.algotrade.notification.config.Times;

/** Which periods have been reported. */
@Repository
public class ReportRuns {

	/** @param emails how many traders were written to */
	public record Run(Period period, TradingMode mode, LocalDate from, LocalDate to, int emails, Instant finishedAt) {}

	private final JdbcClient jdbc;
	private final Clock clock;

	ReportRuns(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** The last day reported. */
	Optional<LocalDate> last(Period period, TradingMode mode) {
		return jdbc.sql("SELECT max(to_date) FROM report_runs WHERE period = :period AND mode = :mode")
				.param("period", period.name()).param("mode", mode.name()).query(LocalDate.class).optional();
	}

	void done(Period period, TradingMode mode, LocalDate from, LocalDate to, int emails) {
		jdbc.sql("""
				INSERT INTO report_runs (period, mode, from_date, to_date, emails, finished_at)
				VALUES (:period, :mode, :from, :to, :emails, :now) ON CONFLICT DO NOTHING
				""").param("period", period.name()).param("mode", mode.name()).param("from", from).param("to", to)
				.param("emails", emails).param("now", Times.db(clock.instant())).update();
	}

	List<Run> latest(int most) {
		return jdbc.sql("SELECT * FROM report_runs ORDER BY finished_at DESC, period, mode LIMIT :most").param("most", most)
				.query((rs, i) -> new Run(Period.valueOf(rs.getString("period")), TradingMode.valueOf(rs.getString("mode")),
						rs.getObject("from_date", LocalDate.class), rs.getObject("to_date", LocalDate.class), rs.getInt("emails"),
						Times.read(rs, "finished_at"))).list();
	}
}
