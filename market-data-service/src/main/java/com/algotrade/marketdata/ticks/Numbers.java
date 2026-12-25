package com.algotrade.marketdata.ticks;

import java.math.BigDecimal;

import tools.jackson.databind.JsonNode;

/** Prices as plain decimals: no trailing zeros and never an exponent (1500, not 1.5E+3). */
public final class Numbers {

	private Numbers() {}

	public static BigDecimal plain(BigDecimal value) {
		if (value == null) {
			return null;
		}
		BigDecimal stripped = value.stripTrailingZeros();
		return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
	}

	/** A JSON number as a plain decimal; null when missing or not a number. */
	public static BigDecimal decimal(JsonNode node) {
		return node == null || !node.isNumber() ? null : plain(node.decimalValue());
	}

	/** A JSON number as a long; null when missing or not a number. */
	public static Long whole(JsonNode node) {
		return node == null || !node.isNumber() ? null : node.longValue();
	}
}
