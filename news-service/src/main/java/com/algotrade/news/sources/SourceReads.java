package com.algotrade.news.sources;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.algotrade.news.config.Times;

/** When each source was read last, in the {@code source_reads} table. */
@Repository
public class SourceReads {

	/**
	 * @param workedAt   the last reading that worked; null: none yet
	 * @param error      why the last one failed; null: it worked
	 * @param readsToday on {@code day}
	 */
	public record LastRead(String source, Instant readAt, Instant workedAt, String error, LocalDate day, int readsToday) {

		int readsOn(LocalDate date) {
			return date.equals(day) ? readsToday : 0;
		}
	}

	private final JdbcClient jdbc;

	SourceReads(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** By source; a source never read is not in it. */
	public Map<String, LastRead> all() {
		return jdbc.sql("SELECT * FROM source_reads").query(SourceReads::row).list().stream()
				.collect(Collectors.toMap(LastRead::source, Function.identity()));
	}

	/** Counts a reading before it is made: a request that then fails, or a crash, still counts against the limit. */
	void started(String source, Instant at, LocalDate day) {
		jdbc.sql("""
				INSERT INTO source_reads (source, read_at, day, reads_today) VALUES (:source, :at, :day, 1)
				ON CONFLICT (source) DO UPDATE SET read_at = :at, day = :day,
				    reads_today = CASE WHEN source_reads.day = :day THEN source_reads.reads_today + 1 ELSE 1 END
				""").param("source", source).param("at", Times.db(at)).param("day", day).update();
	}

	void worked(String source, Instant at) {
		jdbc.sql("UPDATE source_reads SET worked_at = :at, error = NULL WHERE source = :source")
				.param("source", source).param("at", Times.db(at)).update();
	}

	void failed(String source, String error) {
		jdbc.sql("UPDATE source_reads SET error = left(:error, 300) WHERE source = :source")
				.param("source", source).param("error", error).update();
	}

	private static LastRead row(ResultSet rs, int row) throws SQLException {
		return new LastRead(rs.getString("source"), Times.read(rs, "read_at"), Times.read(rs, "worked_at"), rs.getString("error"),
				rs.getObject("day", LocalDate.class), rs.getInt("reads_today"));
	}
}
