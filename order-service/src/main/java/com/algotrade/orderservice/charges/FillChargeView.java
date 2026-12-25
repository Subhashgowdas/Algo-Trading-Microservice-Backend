package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.Instant;

import com.algotrade.orderservice.trading.OrderSide;

/**
 * One fill's charges, as recorded when it filled. {@code total} null: not recorded ({@code note} says
 * why). {@code intradayQuantity}: how much of a delivery fill was charged as intraday (bought and sold
 * the same day).
 */
public record FillChargeView(long orderId, String instrument, Segment segment, OrderSide side, int quantity,
		int intradayQuantity, BigDecimal price, BigDecimal turnover, BigDecimal brokerage, BigDecimal stt,
		BigDecimal exchangeFee, BigDecimal sebiFee, BigDecimal stampDuty, BigDecimal ipft, BigDecimal dpCharge,
		BigDecimal gst, BigDecimal total, String ratesBroker, String rateIds, String note, Instant filledAt) {

	public static FillChargeView of(FillCharge c) {
		return new FillChargeView(c.getOrderId(), c.getInstrument(), c.getSegment(), c.getSide(), c.getQuantity(),
				c.getIntradayQuantity(), c.getPrice(), c.getTurnover(), c.getBrokerage(), c.getStt(), c.getExchangeFee(),
				c.getSebiFee(), c.getStampDuty(), c.getIpft(), c.getDpCharge(), c.getGst(), c.getTotal(),
				c.getRatesBroker(), c.getRateIds(), c.getNote(), c.getFilledAt());
	}
}
