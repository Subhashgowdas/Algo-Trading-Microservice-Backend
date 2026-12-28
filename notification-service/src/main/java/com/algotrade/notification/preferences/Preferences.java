package com.algotrade.notification.preferences;

import java.time.Clock;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.algotrade.notification.config.Times;

/** Which emails each user turned off; what nobody chose is on. */
@Repository
public class Preferences {

	private final JdbcClient jdbc;
	private final Clock clock;

	Preferences(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	public boolean wants(long userId, String templateCode) {
		return !turnedOff(userId).contains(templateCode);
	}

	Set<String> turnedOff(long userId) {
		return Set.copyOf(jdbc.sql("SELECT template_code FROM email_preferences WHERE user_id = :user AND NOT enabled")
				.param("user", userId).query(String.class).list());
	}

	void set(long userId, String templateCode, boolean enabled) {
		jdbc.sql("""
				INSERT INTO email_preferences (user_id, template_code, enabled, updated_at) VALUES (:user, :template, :enabled, :now)
				ON CONFLICT (user_id, template_code) DO UPDATE SET enabled = :enabled, updated_at = :now
				""").param("user", userId).param("template", templateCode).param("enabled", enabled)
				.param("now", Times.db(clock.instant())).update();
	}
}
