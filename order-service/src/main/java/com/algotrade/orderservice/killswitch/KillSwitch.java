package com.algotrade.orderservice.killswitch;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A user's kill switch, or the platform's (user 0). */
@Entity
@Table(name = "kill_switches")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class KillSwitch {

	public static final long PLATFORM = 0L;

	@Id
	@Column(name = "user_id")
	private Long userId;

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
