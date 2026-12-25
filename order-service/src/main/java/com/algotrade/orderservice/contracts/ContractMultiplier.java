package com.algotrade.orderservice.contracts;

import java.math.BigDecimal;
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
 * How many exchange units one quantity of an MCX or currency contract is at a broker (Kite: CRUDEOIL 100,
 * USDINR 1000). Kept by the admin; never changed: a new row from its date replaces it.
 */
@Entity
@Immutable
@Table(schema = "public", name = "contract_multipliers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ContractMultiplier {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "broker_code", nullable = false, length = 20)
	private String brokerCode;

	@Column(nullable = false, length = 6)
	private String exchange;

	@Column(nullable = false, length = 40)
	private String underlying;

	@Column(nullable = false, precision = 14, scale = 4)
	private BigDecimal multiplier;

	@Column(name = "effective_from", nullable = false)
	private Instant effectiveFrom;

	@Column(name = "changed_by", nullable = false)
	private long changedBy;

	@Column(length = 300)
	private String note;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	public static ContractMultiplier of(String brokerCode, String exchange, String underlying, BigDecimal multiplier,
			Instant effectiveFrom, long changedBy, String note, Instant now) {
		ContractMultiplier m = new ContractMultiplier();
		m.brokerCode = brokerCode;
		m.exchange = exchange;
		m.underlying = underlying;
		m.multiplier = multiplier;
		m.effectiveFrom = effectiveFrom;
		m.changedBy = changedBy;
		m.note = note;
		m.createdAt = now;
		return m;
	}
}
