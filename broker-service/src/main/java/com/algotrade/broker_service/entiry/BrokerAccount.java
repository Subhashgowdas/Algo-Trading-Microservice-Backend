package com.algotrade.broker_service.entiry;

import java.time.Instant;
import java.util.Map;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A user's connection to one broker. Secret values are only ever stored encrypted
 * (see {@code CredentialCipher}); {@link #maskedFields} holds display-safe hints.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "broker_accounts")
public class BrokerAccount extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** auth-service user id (access token {@code uid}). */
	@Column(name = "user_id", nullable = false, updatable = false)
	private Long userId;

	@Column(name = "broker_code", length = 50, nullable = false, updatable = false)
	private String brokerCode;

	@Column(name = "credentials_enc", nullable = false, columnDefinition = "TEXT")
	private String credentialsEnc;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "masked_fields", columnDefinition = "jsonb", nullable = false)
	private Map<String, String> maskedFields;

	@Column(name = "session_enc", columnDefinition = "TEXT")
	private String sessionEnc;

	@Column(name = "session_expires_at")
	private Instant sessionExpiresAt;

	public BrokerAccount(Long userId, String brokerCode) {
		this.userId = userId;
		this.brokerCode = brokerCode;
	}

	public void clearSession() {
		this.sessionEnc = null;
		this.sessionExpiresAt = null;
	}

	public boolean hasLiveSession(Instant now) {
		return sessionEnc != null && sessionExpiresAt != null && sessionExpiresAt.isAfter(now);
	}
}
