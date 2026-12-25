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
import lombok.Setter;

/** One single-use two-factor backup code; only its SHA-256 is stored. */
@Entity
@Table(name = "two_factor_backup_codes")
@Getter
@Setter
@NoArgsConstructor
public class BackupCode {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "fk_user_id", nullable = false)
	private Long userId;

	@Column(name = "code_hash", nullable = false, length = 64)
	private String codeHash;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	/** Set when the code was used; a used code never works again. */
	@Column(name = "used_at")
	private Instant usedAt;

	public BackupCode(long userId, String codeHash, Instant createdAt) {
		this.userId = userId;
		this.codeHash = codeHash;
		this.createdAt = createdAt;
	}
}
