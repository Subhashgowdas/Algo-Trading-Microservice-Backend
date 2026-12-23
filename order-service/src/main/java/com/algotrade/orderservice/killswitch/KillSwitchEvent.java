package com.algotrade.orderservice.killswitch;

import java.time.Instant;

import org.hibernate.annotations.Immutable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** One engage or release of a kill switch. Never changed. */
@Entity
@Immutable
@Table(schema = "public", name = "kill_switch_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class KillSwitchEvent {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(nullable = false, length = 20)
	private String scope;

	@Column(nullable = false, length = 20)
	private String action;

	@Column(length = 300)
	private String reason;

	@Column(name = "changed_by", nullable = false)
	private long changedBy;

	@Column(nullable = false)
	private Instant at;

	KillSwitchEvent(long userId, String scope, String action, String reason, long changedBy, Instant at) {
		this.userId = userId;
		this.scope = scope;
		this.action = action;
		this.reason = reason;
		this.changedBy = changedBy;
		this.at = at;
	}
}
