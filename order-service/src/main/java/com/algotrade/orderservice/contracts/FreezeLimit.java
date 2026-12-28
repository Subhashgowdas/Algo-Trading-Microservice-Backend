package com.algotrade.orderservice.contracts;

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

/**
 * The most one order may hold (the exchange's freeze quantity) for an underlying, or for every underlying
 * of the exchange ({@code *}). Kept by the admin; never changed: a new row from its date replaces it.
 */
@Entity
@Immutable
@Table(schema = "public", name = "freeze_limits")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class FreezeLimit {

	/** For every underlying of the exchange. */
	public static final String ANY = "*";

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "broker_code", nullable = false, length = 20)
	private String brokerCode;

	@Column(nullable = false, length = 6)
	private String exchange;

	@Column(nullable = false, length = 40)
	private String underlying;

	@Column(name = "max_quantity", nullable = false)
	private int maxQuantity;

	@Column(name = "effective_from", nullable = false)
	private Instant effectiveFrom;

	@Column(name = "changed_by", nullable = false)
	private long changedBy;

	@Column(length = 300)
	private String note;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	public static FreezeLimit of(String brokerCode, String exchange, String underlying, int maxQuantity,
			Instant effectiveFrom, long changedBy, String note, Instant now) {
		FreezeLimit f = new FreezeLimit();
		f.brokerCode = brokerCode;
		f.exchange = exchange;
		f.underlying = underlying;
		f.maxQuantity = maxQuantity;
		f.effectiveFrom = effectiveFrom;
		f.changedBy = changedBy;
		f.note = note;
		f.createdAt = now;
		return f;
	}
}
