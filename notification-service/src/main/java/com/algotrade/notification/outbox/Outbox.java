package com.algotrade.notification.outbox;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.algotrade.notification.config.Times;
import com.algotrade.notification.outbox.Email.Status;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every email to send, in the {@code email_messages} table: added once per idempotency key, in the same
 * transaction as whatever caused it, and sent from there by {@link EmailWorker}.
 */
@Repository
public class Outbox {

	private static final int NOTE_LENGTH = 500;
	private static final TypeReference<Map<String, Object>> MODEL = new TypeReference<>() {};

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final Clock clock;

	Outbox(JdbcClient jdbc, JsonMapper json, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.clock = clock;
	}

	/** @return false when an email with this key was added before: nothing is added */
	public boolean add(String idempotencyKey, long userId, String templateCode, Map<String, ?> model) {
		return jdbc.sql("""
				INSERT INTO email_messages (idempotency_key, user_id, template_code, model, status, next_attempt_at, created_at, updated_at)
				VALUES (:key, :user, :template, CAST(:model AS jsonb), 'QUEUED', :now, :now, :now)
				ON CONFLICT (idempotency_key) DO NOTHING
				""").param("key", idempotencyKey).param("user", userId).param("template", templateCode)
				.param("model", json.writeValueAsString(model)).param("now", now()).update() == 1;
	}

	/** Takes emails that are due, for this caller only (several instances may run side by side). */
	List<Email> claim(int most) {
		return jdbc.sql("""
				UPDATE email_messages SET status = 'SENDING', attempts = attempts + 1, updated_at = :now
				WHERE id IN (SELECT id FROM email_messages WHERE status = 'QUEUED' AND next_attempt_at <= :now
				             ORDER BY next_attempt_at, id LIMIT :most FOR UPDATE SKIP LOCKED)
				RETURNING *
				""").param("now", now()).param("most", most).query(this::row).list();
	}

	/** Emails whose sending never finished (the service was stopped in the middle) are due again. */
	int requeueStuck(Duration after) {
		return jdbc.sql("""
				UPDATE email_messages SET status = 'QUEUED', next_attempt_at = :now, updated_at = :now, note = 'Sending did not finish'
				WHERE status = 'SENDING' AND updated_at < :before
				""").param("now", now()).param("before", Times.db(clock.instant().minus(after))).update();
	}

	void sent(Email email, String recipient, String provider) {
		finish(email, Status.SENT, recipient, provider, null, null);
	}

	void suppressed(Email email, String recipient, String why) {
		finish(email, Status.SUPPRESSED, recipient, null, why, null);
	}

	void failed(Email email, String why) {
		finish(email, Status.FAILED, null, null, why, null);
	}

	void retry(Email email, String why, Duration after) {
		finish(email, Status.QUEUED, null, null, why, clock.instant().plus(after));
	}

	/** Sends an email again, as a new series of tries. @return false when it is waiting or being sent already */
	public boolean resend(long id) {
		return jdbc.sql("""
				UPDATE email_messages
				SET status = 'QUEUED', attempts = 0, next_attempt_at = :now, updated_at = :now, sent_at = NULL, note = 'Asked for again'
				WHERE id = :id AND status IN ('SENT', 'FAILED', 'SUPPRESSED')
				""").param("id", id).param("now", now()).update() == 1;
	}

	public Optional<Email> get(long id) {
		return jdbc.sql("SELECT * FROM email_messages WHERE id = :id").param("id", id).query(this::row).optional();
	}

	/** The newest first. @param before only older than this id; null values: any */
	public List<Email> list(Status status, Long userId, String templateCode, Long before, int most) {
		return jdbc.sql("""
				SELECT * FROM email_messages
				WHERE (CAST(:status AS varchar) IS NULL OR status = :status) AND (CAST(:user AS bigint) IS NULL OR user_id = :user)
				  AND (CAST(:template AS varchar) IS NULL OR template_code = :template) AND (CAST(:before AS bigint) IS NULL OR id < :before)
				ORDER BY id DESC LIMIT :most
				""").param("status", status == null ? null : status.name()).param("user", userId)
				.param("template", templateCode).param("before", before).param("most", most).query(this::row).list();
	}

	int deleteOlderThan(Duration age) {
		return jdbc.sql("DELETE FROM email_messages WHERE created_at < :before AND status NOT IN ('QUEUED', 'SENDING')")
				.param("before", Times.db(clock.instant().minus(age))).update();
	}

	private void finish(Email email, Status status, String recipient, String provider, String note, Instant nextAttemptAt) {
		jdbc.sql("""
				UPDATE email_messages
				SET status = :status, recipient = COALESCE(:recipient, recipient), provider = :provider, note = :note,
				    next_attempt_at = COALESCE(:next, next_attempt_at), updated_at = :now, sent_at = :sent
				WHERE id = :id
				""").param("status", status.name()).param("recipient", recipient).param("provider", provider)
				.param("note", note == null || note.length() <= NOTE_LENGTH ? note : note.substring(0, NOTE_LENGTH))
				.param("next", nextAttemptAt == null ? null : Times.db(nextAttemptAt)).param("now", now())
				.param("sent", status == Status.SENT ? now() : null).param("id", email.id()).update();
	}

	private Object now() {
		return Times.db(clock.instant());
	}

	private Email row(ResultSet rs, int index) throws SQLException {
		return new Email(rs.getLong("id"), rs.getString("idempotency_key"), rs.getLong("user_id"), rs.getString("template_code"),
				json.readValue(rs.getString("model"), MODEL), Status.valueOf(rs.getString("status")), rs.getInt("attempts"),
				Times.read(rs, "next_attempt_at"), rs.getString("recipient"), rs.getString("provider"), rs.getString("note"),
				Times.read(rs, "created_at"), Times.read(rs, "updated_at"), Times.read(rs, "sent_at"));
	}
}
