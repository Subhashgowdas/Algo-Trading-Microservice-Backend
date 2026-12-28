package com.algotrade.news.events;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.algotrade.news.config.Times;
import com.algotrade.news.stories.Fingerprint;

/** The calendar, in the {@code market_events} table. */
@Repository
public class MarketEvents {

	private final JdbcClient jdbc;
	private final Clock clock;

	MarketEvents(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** Keeps the events not seen before. @return how many were new */
	public int add(Collection<MarketEvent> events) {
		int added = 0;
		for (MarketEvent event : events) {
			added += jdbc.sql("""
					INSERT INTO market_events (fingerprint, source, kind, event_date, company, symbol, detail, read_at)
					VALUES (:fingerprint, :source, :kind, :date, :company, :symbol, :detail, :now)
					ON CONFLICT (fingerprint) DO NOTHING
					""").param("fingerprint", Fingerprint.of(event.company(), event.date(), event.detail()))
					.param("source", event.source()).param("kind", event.kind().name()).param("date", event.date())
					.param("company", event.company()).param("symbol", event.symbol()).param("detail", event.detail())
					.param("now", Times.db(clock.instant())).update();
		}
		return added;
	}

	/** Of these days, both included, in the order they come. */
	public List<MarketEvent> between(LocalDate from, LocalDate until) {
		return jdbc.sql("SELECT * FROM market_events WHERE event_date BETWEEN :from AND :until ORDER BY event_date, company, id")
				.param("from", from).param("until", until).query(MarketEvents::row).list();
	}

	public int deleteBefore(LocalDate day) {
		return jdbc.sql("DELETE FROM market_events WHERE event_date < :day").param("day", day).update();
	}

	private static MarketEvent row(ResultSet rs, int row) throws SQLException {
		return new MarketEvent(rs.getString("source"), EventKind.valueOf(rs.getString("kind")),
				rs.getObject("event_date", LocalDate.class), rs.getString("company"), rs.getString("symbol"), rs.getString("detail"));
	}
}
