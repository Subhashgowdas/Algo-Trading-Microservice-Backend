package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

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
 * One trader's results on one account for one day (daily_snapshots, on its side): written once,
 * after the day, from the plans closed and the fills made that day, and never changed.
 */
@Entity
@Immutable
@Table(name = "daily_snapshots")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DailySnapshot {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(name = "broker_code", nullable = false, length = 20)
	private String brokerCode;

	@Column(nullable = false)
	private LocalDate day;

	@Column(nullable = false)
	private int trades;

	@Column(nullable = false)
	private int wins;

	@Column(nullable = false)
	private int losses;

	@Column(name = "gross_pnl", nullable = false, precision = 16, scale = 2)
	private BigDecimal grossPnl;

	/** Null when a fill of the day was not recorded. */
	@Column(precision = 16, scale = 2)
	private BigDecimal charges;

	@Column(name = "net_pnl", precision = 16, scale = 2)
	private BigDecimal netPnl;

	@Column(nullable = false)
	private int fills;

	/** Paper: the account's cash at the day's end; null on live, or when written later. */
	@Column(name = "cash_end", precision = 16, scale = 2)
	private BigDecimal cashEnd;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	static DailySnapshot of(long userId, String brokerCode, LocalDate day, int trades, int wins, int losses,
			BigDecimal grossPnl, BigDecimal charges, int fills, BigDecimal cashEnd, Instant now) {
		DailySnapshot s = new DailySnapshot();
		s.userId = userId;
		s.brokerCode = brokerCode;
		s.day = day;
		s.trades = trades;
		s.wins = wins;
		s.losses = losses;
		s.grossPnl = grossPnl;
		s.charges = charges;
		s.netPnl = charges == null ? null : grossPnl.subtract(charges);
		s.fills = fills;
		s.cashEnd = cashEnd;
		s.createdAt = now;
		return s;
	}
}
