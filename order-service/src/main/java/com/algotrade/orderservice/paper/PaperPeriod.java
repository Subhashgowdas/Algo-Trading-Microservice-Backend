package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Instant;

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
 * One run of a trader's paper account (paper.paper_periods): from its start (the first use, or a
 * reset) to the next reset. Its trades are the paper plans closed between the two; when it ends, its
 * results are frozen here, so a reset never loses history.
 */
@Entity
@Table(schema = "paper", name = "paper_periods")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaperPeriod {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	@Column(nullable = false)
	private int number;

	@Column(name = "starting_capital", nullable = false, precision = 16, scale = 2)
	private BigDecimal startingCapital;

	@Column(name = "started_at", nullable = false)
	private Instant startedAt;

	/** Null: the current period. */
	@Column(name = "ended_at")
	private Instant endedAt;

	@Column(name = "ending_cash", precision = 16, scale = 2)
	private BigDecimal endingCash;

	private Integer trades;

	private Integer wins;

	@Column(name = "gross_pnl", precision = 16, scale = 2)
	private BigDecimal grossPnl;

	/** Null when a trade's charges were not recorded. */
	@Column(precision = 16, scale = 2)
	private BigDecimal charges;

	@Column(name = "net_pnl", precision = 16, scale = 2)
	private BigDecimal netPnl;

	public static PaperPeriod start(long userId, int number, BigDecimal startingCapital, Instant at) {
		PaperPeriod p = new PaperPeriod();
		p.userId = userId;
		p.number = number;
		p.startingCapital = startingCapital;
		p.startedAt = at;
		return p;
	}

	public void end(Instant at, BigDecimal endingCash, int trades, int wins, BigDecimal grossPnl, BigDecimal charges) {
		this.endedAt = at;
		this.endingCash = endingCash;
		this.trades = trades;
		this.wins = wins;
		this.grossPnl = grossPnl;
		this.charges = charges;
		this.netPnl = charges == null ? null : grossPnl.subtract(charges);
	}
}
