package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;

import com.algotrade.orderservice.trading.OrderStatus;

/**
 * An order as the broker sees it, in our terms: from a lookup by tag, or pushed as an update.
 *
 * @param status         OPEN, FILLED, CANCELLED or REJECTED (never one of our in-between states)
 * @param fillPrice      average fill price when FILLED
 * @param brokerStatus   the broker's own status word, kept beside ours
 * @param limitPrice     the order's price now (LIMIT, SL), when the broker says; changes are confirmed from it
 * @param triggerPrice   the order's trigger now (SL, SL_M), when the broker says
 * @param message        the broker's reason when REJECTED or CANCELLED
 * @param filledQuantity units filled so far, when the broker says (null: not told). Above zero on a
 *                       CANCELLED or REJECTED order means a partial fill: part of the order is a position
 * @param triggered      an OPEN stop order (SL) whose trigger was reached: it waits at its limit now
 */
public record BrokerOrderReport(String brokerOrderId, String tag, OrderStatus status, BigDecimal fillPrice,
		String brokerStatus, String message, Integer filledQuantity, BigDecimal limitPrice, BigDecimal triggerPrice,
		boolean triggered) {

	public BrokerOrderReport {
		if (status.isLive() && status != OrderStatus.OPEN) {
			throw new IllegalArgumentException("A broker reports OPEN or a final state, not " + status);
		}
	}

	/** A report of an order that is no triggered stop. */
	public BrokerOrderReport(String brokerOrderId, String tag, OrderStatus status, BigDecimal fillPrice,
			String brokerStatus, String message, Integer filledQuantity, BigDecimal limitPrice, BigDecimal triggerPrice) {
		this(brokerOrderId, tag, status, fillPrice, brokerStatus, message, filledQuantity, limitPrice, triggerPrice, false);
	}

	/** The same report under our tag. */
	public BrokerOrderReport withTag(String ours) {
		return new BrokerOrderReport(brokerOrderId, ours, status, fillPrice, brokerStatus, message, filledQuantity,
				limitPrice, triggerPrice, triggered);
	}

	/** A report without the order's current prices. */
	public BrokerOrderReport(String brokerOrderId, String tag, OrderStatus status, BigDecimal fillPrice,
			String brokerStatus, String message, Integer filledQuantity) {
		this(brokerOrderId, tag, status, fillPrice, brokerStatus, message, filledQuantity, null, null);
	}

	/** A report that says nothing about partial fills (the paper broker fills whole orders). */
	public BrokerOrderReport(String brokerOrderId, String tag, OrderStatus status, BigDecimal fillPrice,
			String brokerStatus, String message) {
		this(brokerOrderId, tag, status, fillPrice, brokerStatus, message, null, null, null);
	}

	/** Part of the order filled before it was cancelled or rejected. */
	public boolean isPartialFill(int orderQuantity) {
		return filledQuantity != null && filledQuantity > 0 && filledQuantity < orderQuantity
				&& (status == OrderStatus.CANCELLED || status == OrderStatus.REJECTED);
	}
}
