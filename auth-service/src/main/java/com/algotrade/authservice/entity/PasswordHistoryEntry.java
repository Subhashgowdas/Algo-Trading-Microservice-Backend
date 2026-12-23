package com.algotrade.authservice.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A password hash the user had, so a new password cannot repeat one of the last few. */
@Entity
@Table(name = "password_history")
@Getter
@NoArgsConstructor
public class PasswordHistoryEntry {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "fk_user_id", nullable = false)
	private Long userId;

	@Column(name = "password_hash", nullable = false, length = 255)
	private String passwordHash;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	public PasswordHistoryEntry(long userId, String passwordHash, Instant createdAt) {
		this.userId = userId;
		this.passwordHash = passwordHash;
		this.createdAt = createdAt;
	}
}
