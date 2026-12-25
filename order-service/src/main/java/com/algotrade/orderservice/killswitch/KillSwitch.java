package com.algotrade.orderservice.killswitch;

import java.io.Serializable;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * One of a user's kill switches, or the platform's (user 0, scope ALL). A user has one per account
 * (scope PAPER, or a live broker's code such as ZERODHA) and one that stops everything (scope ALL).
 */
@Entity
@IdClass(KillSwitch.Key.class)
@Table(schema = "public", name = "kill_switches")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class KillSwitch {

	public static final long PLATFORM = 0L;
	/** Stops everything: paper and every live broker. */
	public static final String ALL = "ALL";

	public record Key(Long userId, String scope) implements Serializable {}

	@Id
	@Column(name = "user_id")
	private Long userId;

	@Id
	@Column(nullable = false, length = 20)
	private String scope;

	@Column(nullable = false)
	private boolean engaged;

	@Column(length = 300)
	private String reason;

	@Column(name = "changed_by", nullable = false)
	private long changedBy;

	@Column(name = "engaged_at")
	private Instant engagedAt;

	/** A requested release takes effect at this time (the next day, for a trader). */
	@Column(name = "release_at")
	private Instant releaseAt;

	@Version
	private long version;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** On now: engaged and no release due yet. */
	public boolean isOn(Instant now) {
		return engaged && (releaseAt == null || now.isBefore(releaseAt));
	}

	void engage(String reason, long by, Instant now) {
		engaged = true;
		this.reason = reason;
		changedBy = by;
		engagedAt = now;
		releaseAt = null;
		updatedAt = now;
	}

	void releaseAt(Instant when, long by, Instant now) {
		releaseAt = when;
		changedBy = by;
		updatedAt = now;
	}

	void release(long by, Instant now) {
		engaged = false;
		releaseAt = null;
		changedBy = by;
		updatedAt = now;
	}
}
