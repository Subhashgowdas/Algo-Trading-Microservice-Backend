package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

import org.hibernate.annotations.Immutable;

import com.algotrade.orderservice.charges.ChargesCalculator.Breakdown;
import com.algotrade.orderservice.charges.MtfRates.Cost;
import com.algotrade.orderservice.trading.TradePlan;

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
 * What holding an MTF position cost (holding_costs, on its own side): the interest of one day, or the charge
 * for pledging or unpledging its shares. Written once per plan, kind and day.
 */
@Entity
@Immutable
@Table(name = "holding_costs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class HoldingCost implements Charged {

	public enum Kind {
		INTEREST("MTF interest"), PLEDGE("Pledge charge"), UNPLEDGE("Unpledge charge");

		private final String label;

		Kind(String label) {
			this.label = label;
		}
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "plan_id", nullable = false)
	private long planId;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "broker_code", nullable = false, length = 20)
	private String brokerCode;

	@Column(name = "rates_broker", length = 20)
	private String ratesBroker;

	@Column(nullable = false, length = 50)
	private String instrument;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Kind kind;

	/** The day it is for. */
	@Column(nullable = false)
	private LocalDate day;

	/** What the broker funded: the position at its entry, less the margin paid. */
	@Column(nullable = false, precision = 16, scale = 2)
	private BigDecimal borrowed;

	@Column(nullable = false, precision = 14, scale = 2)
	private BigDecimal amount;

	@Column(nullable = false, precision = 14, scale = 2)
	private BigDecimal gst;

	/** Null when no rate covered it. */
	@Column(precision = 14, scale = 2)
	private BigDecimal total;

	@Column(name = "rate_ids", length = 300)
	private String rateIds;

	/** When it became due. */
	@Column(nullable = false)
	private Instant at;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	/** @param cost null: no rate covers it, so it is kept as not known */
	static HoldingCost of(TradePlan plan, String ratesBroker, Kind kind, LocalDate day, BigDecimal borrowed, Cost cost,
			Instant at, Instant now) {
		HoldingCost c = new HoldingCost();
		c.planId = plan.getId();
		c.userId = plan.getUserId();
		c.brokerCode = plan.getBrokerCode();
		c.ratesBroker = ratesBroker;
		c.instrument = plan.getInstrument();
		c.kind = kind;
		c.day = day;
		c.borrowed = borrowed;
		c.amount = cost == null ? BigDecimal.ZERO : cost.amount();
		c.gst = cost == null ? BigDecimal.ZERO : cost.gst();
		c.total = cost == null ? null : cost.total();
		c.rateIds = cost == null ? null : cost.rateIds().stream().map(String::valueOf).collect(Collectors.joining(","));
		c.at = at;
		c.createdAt = now;
		return c;
	}

	/** "MTF interest for 2026-12-24 on ₹31000.00 borrowed": for the journal. */
	public String describe() {
		return kind.label + " for " + day + (kind == Kind.INTEREST ? " on ₹" + borrowed + " borrowed" : "")
				+ (total == null ? ": no rate covers it, so it is not known." : ".");
	}

	@Override
	public BigDecimal getInterest() {
		return kind == Kind.INTEREST ? amount : BigDecimal.ZERO;
	}

	@Override
	public BigDecimal getPledge() {
		return kind == Kind.INTEREST ? BigDecimal.ZERO : amount;
	}

	/** Only its GST and total are among a trade's own items; the rest is {@link #getInterest} or {@link #getPledge}. */
	@Override
	public Breakdown breakdown() {
		BigDecimal zero = BigDecimal.ZERO.setScale(2);
		return new Breakdown(zero, zero, zero, zero, zero, zero, zero, zero, gst, total == null ? zero : total, List.of());
	}
}
