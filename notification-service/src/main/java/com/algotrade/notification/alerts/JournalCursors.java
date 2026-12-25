package com.algotrade.notification.alerts;

import java.time.Clock;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.algotrade.notification.clients.TradingMode;
import com.algotrade.notification.config.Times;

/** How far order-service's journal has been read for each alert, so none is missed or sent twice after a restart. */
@Repository
class JournalCursors {

	private final JdbcClient jdbc;
	private final Clock clock;

	JournalCursors(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** Null: never read. */
	Long get(String template, TradingMode mode) {
		return jdbc.sql("SELECT last_id FROM journal_cursors WHERE template_code = :template AND mode = :mode")
				.param("template", template).param("mode", mode.name()).query(Long.class).optional().orElse(null);
	}

	void set(String template, TradingMode mode, long lastId) {
		jdbc.sql("""
				INSERT INTO journal_cursors (template_code, mode, last_id, updated_at) VALUES (:template, :mode, :last, :now)
				ON CONFLICT (template_code, mode) DO UPDATE SET last_id = :last, updated_at = :now
				""").param("template", template).param("mode", mode.name()).param("last", lastId)
				.param("now", Times.db(clock.instant())).update();
	}
}
