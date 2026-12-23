package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.Instant;

import com.algotrade.orderservice.trading.OrderSide;

/**
 * A correction of a fill's charges, made when a later fill of the same scrip and day met it. Each
 * amount is the change (negative: given back); {@code total} null: not recorded.
 */
public record ChargeAdjustmentView(long orderId, long causedByOrderId, String instrument, OrderSide side,
		int quantity, BigDecimal price, BigDecimal turnover, BigDecimal brokerage, BigDecimal stt,
		BigDecimal exchangeFee, BigDecimal sebiFee, BigDecimal stampDuty, BigDecimal ipft, BigDecimal dpCharge,
		BigDecimal gst, BigDecimal total, String ratesBroker, String rateIds, String note, Instant at) {

	public static ChargeAdjustmentView of(ChargeAdjustment a) {
		return new ChargeAdjustmentView(a.getOrderId(), a.getCausedByOrderId(), a.getInstrument(), a.getSide(),
				a.getQuantity(), a.getPrice(), a.getTurnover(), a.getBrokerage(), a.getStt(), a.getExchangeFee(),
				a.getSebiFee(), a.getStampDuty(), a.getIpft(), a.getDpCharge(), a.getGst(), a.getTotal(),
				a.getRatesBroker(), a.getRateIds(), a.getNote(), a.getAt());
	}
}
