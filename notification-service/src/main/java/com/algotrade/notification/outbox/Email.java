package com.algotrade.notification.outbox;

import java.time.Instant;
import java.util.Map;

/**
 * An email as stored: what it says is made when it is sent, from its template and {@code model}.
 *
 * @param attempts  tries so far
 * @param recipient the address it went to; null until it was tried
 * @param note      the last error, or why it was not sent
 */
public record Email(long id, String idempotencyKey, long userId, String templateCode, Map<String, Object> model,
		Status status, int attempts, Instant nextAttemptAt, String recipient, String provider, String note, Instant createdAt,
		Instant updatedAt, Instant sentAt) {

	public enum Status {
		/** Waits for its next try. */
		QUEUED,
		/** Being sent right now. */
		SENDING,
		/** A mail provider accepted it. */
		SENT,
		/** Given up after every try; an admin can send it again. */
		FAILED,
		/** Not sent on purpose: {@code note} says why. */
		SUPPRESSED
	}
}
