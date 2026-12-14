package com.algotrade.broker_service.entity;

import java.util.Locale;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import tools.jackson.databind.JsonNode;

@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "broker_metadata")
public class BrokerMetadata extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@NotBlank
	@Size(max = 50)
	@Column(name = "broker_code", length = 50, unique = true, nullable = false, updatable = false)
	private String brokerCode;

	@NotBlank
	@Size(max = 100)
	@Column(name = "display_name", length = 100, nullable = false)
	private String displayName;

	@NotBlank
	@Column(name = "base_url", length = 255, nullable = false)
	private String baseUrl;

	@NotBlank
	@Column(name = "auth_url", length = 255, nullable = false)
	private String authUrl;

	@NotNull
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "endpoints", columnDefinition = "jsonb", nullable = false)
	private JsonNode endpoints;

	@NotNull
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "capabilities", columnDefinition = "jsonb", nullable = false)
	private JsonNode capabilities;

	@NotNull
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "dictionary", columnDefinition = "jsonb", nullable = false)
	private JsonNode dictionary;

	@NotNull
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "field_rules", columnDefinition = "jsonb", nullable = false)
	private JsonNode fieldRules;

	@NotNull
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "rate_limits", columnDefinition = "jsonb", nullable = false)
	private JsonNode rateLimits;

	/** Credential form for this broker: [{name, label, secret, required, maxLength}]. */
	@NotNull
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "credential_fields", columnDefinition = "jsonb", nullable = false)
	private JsonNode credentialFields;

	/**
	 * The published version: 0 for rows loaded by the SQL seed script, then +1 on every publish
	 * through the admin API (which checks it, so two admins cannot overwrite each other).
	 */
	@Column(name = "version", nullable = false)
	private long version;

	@PrePersist
	@PreUpdate
	private void normalizeBrokerCode() {
		if (brokerCode != null) {
			brokerCode = brokerCode.trim().toUpperCase(Locale.ROOT);
		}
	}
}