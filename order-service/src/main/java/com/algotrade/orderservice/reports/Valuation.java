package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.math.RoundingMode;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/**
 * What an account is made of.
 *
 * @param cash          free funds
 * @param usedMargin    set aside by open positions and waiting entries
 * @param positionsPnl  of the open positions, at the last price
 * @param holdingsCost  the demat shares at their average price
 * @param holdingsValue and at the last price
 * @param total         cash, used margin, the positions' P&L and the holdings' value
 */
@Embeddable
public record Valuation(
		@Column(nullable = false, precision = 16, scale = 2) BigDecimal cash,
		@Column(name = "used_margin", nullable = false, precision = 16, scale = 2) BigDecimal usedMargin,
		@Column(name = "positions_pnl", nullable = false, precision = 16, scale = 2) BigDecimal positionsPnl,
		@Column(name = "holdings_cost", nullable = false, precision = 16, scale = 2) BigDecimal holdingsCost,
		@Column(name = "holdings_value", nullable = false, precision = 16, scale = 2) BigDecimal holdingsValue,
		@Column(nullable = false, precision = 16, scale = 2) BigDecimal total) {

	static Valuation of(BigDecimal cash, BigDecimal usedMargin, BigDecimal positionsPnl, BigDecimal holdingsCost,
			BigDecimal holdingsValue) {
		return new Valuation(money(cash), money(usedMargin), money(positionsPnl), money(holdingsCost), money(holdingsValue),
				money(cash.add(usedMargin).add(positionsPnl).add(holdingsValue)));
	}

	private static BigDecimal money(BigDecimal value) {
		return value.setScale(2, RoundingMode.HALF_UP);
	}
}
