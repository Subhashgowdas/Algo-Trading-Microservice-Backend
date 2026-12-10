package com.algotrade.broker_service.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A user's connection to one broker. Secret values are only ever stored encrypted
 * (see {@code CredentialCipher}); masked hints for display are computed when read.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "broker_accounts")
public class BrokerAccount {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** auth-service {@code users.id} (the access token's {@code uid}); that table is in another database. */
	@Column(name = "fk_user_id", nullable = false, updatable = false)
	private Long userId;

	/** {@code broker_metadata.broker_code}. */
	@Column(name = "fk_broker_code", length = 50, nullable = false, updatable = false)
	private String brokerCode;

	/** Encrypted JSON of the broker's credential form, e.g. apiKey and apiSecret. */
	@Column(name = "encrypted_credentials", nullable = false, columnDefinition = "TEXT")
	private String encryptedCredentials;

	/** Encrypted daily broker access token; null when not logged in to the broker. */
	@Column(name = "encrypted_access_token", columnDefinition = "TEXT")
	private String encryptedAccessToken;

	@Column(name = "access_token_expires_at")
	private Instant accessTokenExpiresAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	public BrokerAccount(Long userId, String brokerCode) {
		this.userId = userId;
		this.brokerCode = brokerCode;
	}

	public void clearSession() {
		this.encryptedAccessToken = null;
		this.accessTokenExpiresAt = null;
	}

	public boolean hasLiveSession(Instant now) {
		return encryptedAccessToken != null && accessTokenExpiresAt != null && accessTokenExpiresAt.isAfter(now);
	}

	@PrePersist
	void onCreate() {
		Instant now = Instant.now();
		createdAt = now;
		updatedAt = now;
	}

	@PreUpdate
	void onUpdate() {
		updatedAt = Instant.now();
	}
}
