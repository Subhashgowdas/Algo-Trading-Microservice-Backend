package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.Instant;

import org.hibernate.annotations.Immutable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * One charge of a broker's trades, from a date (public.charge_rates). Never changed: a new rate is a
 * new row from its own date, so every fill is priced with the rates of its time.
 */
@Entity
@Immutable
@Table(schema = "public", name = "charge_rates")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChargeRate {

	public enum Component {
		BROKERAGE, STT, EXCHANGE, SEBI, STAMP, IPFT, DP, GST,
		/** MTF interest: percent a day of the amount borrowed. */
		INTEREST,
		/** Pledging or unpledging one stock bought with MTF. */
		PLEDGE;

		/** Charged on a fill; the others come with holding the shares ({@link MtfRates}). */
		boolean onFill() {
			return this != INTEREST && this != PLEDGE;
		}
	}

	public enum Side { BUY, SELL, BOTH }

	/** For every exchange. */
	public static final String ANY_EXCHANGE = "*";

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "broker_code", nullable = false, length = 20)
	private String brokerCode;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Segment segment;

	@Column(nullable = false, length = 6)
	private String exchange;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 12)
	private Component component;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 4)
	private Side side;

	/** Of the fill's value; for GST, of the taxable charges. */
	@Column(nullable = false, precision = 12, scale = 8)
	private BigDecimal percent;

	/** Rupees per fill. */
	@Column(nullable = false, precision = 12, scale = 2)
	private BigDecimal flat;

	/** At most this per fill; null: no cap. */
	@Column(precision = 12, scale = 2)
	private BigDecimal cap;

	/** GST is charged on it. */
	@Column(nullable = false)
	private boolean taxable;

	@Column(name = "effective_from", nullable = false)
	private Instant effectiveFrom;

	@Column(name = "changed_by", nullable = false)
	private long changedBy;

	@Column(length = 300)
	private String note;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	public static ChargeRate of(String brokerCode, Segment segment, String exchange, Component component, Side side,
			BigDecimal percent, BigDecimal flat, BigDecimal cap, boolean taxable, Instant effectiveFrom, long changedBy,
			String note, Instant now) {
		ChargeRate rate = new ChargeRate();
		rate.brokerCode = brokerCode;
		rate.segment = segment;
		rate.exchange = exchange;
		rate.component = component;
		rate.side = side;
		rate.percent = percent;
		rate.flat = flat;
		rate.cap = cap;
		rate.taxable = taxable;
		rate.effectiveFrom = effectiveFrom;
		rate.changedBy = changedBy;
		rate.note = note;
		rate.createdAt = now;
		return rate;
	}
}
