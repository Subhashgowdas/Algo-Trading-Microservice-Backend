package com.algotrade.authservice.entity;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "refresh_tokens")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RefreshToken {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "token_hash", nullable = false, unique = true, length = 64) // SHA-256, lower-case hex
	private String tokenHash;

	/** The login this token belongs to; every rotation keeps it. One session = one signed-in browser. */
	@Column(name = "session_id", nullable = false, updatable = false)
	private UUID sessionId;

	@Column(name = "session_started_at", nullable = false, updatable = false)
	private Instant sessionStartedAt;

	/** The browser that last used the session, for the Sessions page (truncated). */
	@Column(name = "user_agent", length = 256)
	private String userAgent;

	@Column(name = "ip_address", length = 45)
	private String ipAddress;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "fk_user_id", nullable = false)
	private User user;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	@Column(nullable = false)
	private boolean revoked;

	/** Set together with {@code revoked}; decides whether reuse of this token means theft. */
	@Enumerated(EnumType.STRING)
	@Column(name = "revoked_reason", length = 20)
	private RevokeReason revokedReason;

	public void revoke(RevokeReason reason) {
		this.revoked = true;
		this.revokedReason = reason;
	}

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@PrePersist
	protected void onCreate() {
		createdAt = Instant.now();
	}
}