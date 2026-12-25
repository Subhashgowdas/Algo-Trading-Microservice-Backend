package com.algotrade.authservice.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A user's authenticator app (TOTP). No row: two-factor is not set up. */
@Entity
@Table(name = "user_two_factor")
@Getter
@Setter
@NoArgsConstructor
public class UserTwoFactor {

	@Id
	@Column(name = "fk_user_id")
	private Long userId;

	/** The shared secret, AES-256-GCM encrypted and bound to the user (SecretCipher). */
	@Column(name = "secret_ciphertext", nullable = false, length = 255)
	private String secretCiphertext;

	@Column(name = "enabled_at", nullable = false)
	private Instant enabledAt;

	/** The 30-second step of the last accepted code: a code is accepted at most once. */
	@Column(name = "last_used_step", nullable = false)
	private long lastUsedStep;

	public UserTwoFactor(long userId, String secretCiphertext, Instant enabledAt, long lastUsedStep) {
		this.userId = userId;
		this.secretCiphertext = secretCiphertext;
		this.enabledAt = enabledAt;
		this.lastUsedStep = lastUsedStep;
	}
}
