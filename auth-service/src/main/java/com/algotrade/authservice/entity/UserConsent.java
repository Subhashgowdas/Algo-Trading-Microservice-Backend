package com.algotrade.authservice.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A consent the user gave or declined, with the document version, time and client (DPDP Act record). */
@Entity
@Table(name = "user_consents")
@Getter
@NoArgsConstructor
public class UserConsent {

	public enum Type { TERMS, PRIVACY, RISK_DISCLOSURE, MARKETING }

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "fk_user_id", nullable = false)
	private Long userId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private Type consent;

	@Column(name = "document_version", nullable = false, length = 20)
	private String documentVersion;

	@Column(nullable = false)
	private boolean granted;

	@Column(name = "recorded_at", nullable = false)
	private Instant recordedAt;

	@Column(name = "ip_address", length = 45)
	private String ipAddress;

	@Column(name = "user_agent", length = 256)
	private String userAgent;

	public UserConsent(long userId, Type consent, String documentVersion, boolean granted, Instant recordedAt,
			String ipAddress, String userAgent) {
		this.userId = userId;
		this.consent = consent;
		this.documentVersion = documentVersion;
		this.granted = granted;
		this.recordedAt = recordedAt;
		this.ipAddress = ipAddress;
		this.userAgent = userAgent;
	}
}
