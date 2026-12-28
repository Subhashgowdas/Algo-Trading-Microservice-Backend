package com.algotrade.notification.outbox;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.algotrade.notification.config.Times;

/** Addresses nothing is sent to: a refused one tried again and again harms every other email's delivery. */
@Repository
public class Suppressions {

	private static final int REASON_LENGTH = 300;

	public record Suppression(String address, String reason, Instant createdAt) {}

	private final JdbcClient jdbc;
	private final Clock clock;

	Suppressions(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	boolean has(String address) {
		return jdbc.sql("SELECT EXISTS (SELECT 1 FROM email_suppressions WHERE address = :address)")
				.param("address", key(address)).query(Boolean.class).single();
	}

	/** One that is there already keeps its first reason. */
	public void add(String address, String reason) {
		jdbc.sql("INSERT INTO email_suppressions (address, reason, created_at) VALUES (:address, :reason, :now) ON CONFLICT DO NOTHING")
				.param("address", key(address))
				.param("reason", reason.length() <= REASON_LENGTH ? reason : reason.substring(0, REASON_LENGTH))
				.param("now", Times.db(clock.instant())).update();
	}

	/** @return false when it was not there */
	public boolean remove(String address) {
		return jdbc.sql("DELETE FROM email_suppressions WHERE address = :address").param("address", key(address)).update() == 1;
	}

	public List<Suppression> all() {
		return jdbc.sql("SELECT * FROM email_suppressions ORDER BY created_at DESC, address").query((rs, i) -> new Suppression(
				rs.getString("address"), rs.getString("reason"), Times.read(rs, "created_at"))).list();
	}

	private static String key(String address) {
		return address.trim().toLowerCase(Locale.ROOT);
	}
}
