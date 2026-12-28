package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.util.List;

/**
 * The engine's verdict on a strategy as a whole. Approved only when every check passed.
 *
 * @param risk            what it can lose: its stop-loss, or its largest loss when that is less; null: not limited
 * @param maxLoss         the most it can lose at expiry; null: not limited, or a leg has no price
 * @param premium         received (positive) or paid (negative) for its legs; null: a leg has no price
 * @param contractValue   the full contract value of its legs added up
 * @param margin          what all legs set aside together; null: not known
 * @param availableMargin what new positions may still use
 */
public record StrategyDecision(boolean approved, BigDecimal risk, BigDecimal maxLoss, BigDecimal premium,
		BigDecimal contractValue, BigDecimal margin, BigDecimal availableMargin, List<Check> checks) {}
