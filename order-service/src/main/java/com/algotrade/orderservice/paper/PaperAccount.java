package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A user's paper money. Its row lock serialises every change to the user's plans and orders. */
@Entity
@Table(schema = "paper", name = "paper_accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaperAccount {

	@Id
	@Column(name = "user_id")
	private Long userId;

	@Column(name = "starting_capital", nullable = false, precision = 16, scale = 2)
	private BigDecimal startingCapital;

	@Column(nullable = false, precision = 16, scale = 2)
	private BigDecimal cash;

	/** How much worse than the price a paper market or stop order fills, in percent; 0: off (the default). */
	@Column(name = "slippage_percent", nullable = false, precision = 6, scale = 4)
	private BigDecimal slippagePercent = BigDecimal.ZERO;

	@Version
	private long version;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** Sets money aside for a position (its entry value). */
	public void block(BigDecimal amount, Instant now) {
		cash = cash.subtract(amount);
		updatedAt = now;
	}

	/** Returns a position's money, with its profit or loss. */
	public void release(BigDecimal blocked, BigDecimal pnl, Instant now) {
		cash = cash.add(blocked).add(pnl);
		updatedAt = now;
	}

	public void slippage(BigDecimal percent, Instant now) {
		slippagePercent = percent;
		updatedAt = now;
	}

	/** A fill's brokerage, taxes and fees, taken from the cash as a broker takes them. */
	public void charge(BigDecimal amount, Instant now) {
		cash = cash.subtract(amount);
		updatedAt = now;
	}

	public void reset(BigDecimal capital, Instant now) {
		startingCapital = capital;
		cash = capital;
		updatedAt = now;
	}
}
