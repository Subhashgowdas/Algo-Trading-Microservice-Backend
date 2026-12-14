package com.algotrade.broker_service.entity;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import tools.jackson.databind.JsonNode;

/**
 * One published version of a broker's metadata. Rows are only ever added: they are the audit
 * trail, the source of a diff, and what a rollback republishes.
 */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "broker_metadata_history")
public class BrokerMetadataHistory {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "broker_code", length = 50, nullable = false, updatable = false)
	private String brokerCode;

	@Column(name = "version", nullable = false, updatable = false)
	private long version;

	/** The whole published document (see {@code BrokerMetadataDocument}). */
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "snapshot", columnDefinition = "jsonb", nullable = false, updatable = false)
	private JsonNode snapshot;

	@Column(name = "note", length = 500, nullable = false, updatable = false)
	private String note;

	/** auth-service user id of the admin who published. */
	@Column(name = "published_by", nullable = false, updatable = false)
	private long publishedBy;

	@Column(name = "published_at", nullable = false, updatable = false)
	private Instant publishedAt;

	public BrokerMetadataHistory(String brokerCode, long version, JsonNode snapshot, String note, long publishedBy,
			Instant publishedAt) {
		this.brokerCode = brokerCode;
		this.version = version;
		this.snapshot = snapshot;
		this.note = note;
		this.publishedBy = publishedBy;
		this.publishedAt = publishedAt;
	}
}
