package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;
import java.util.List;

/**
 * A GTT as the broker holds it.
 *
 * @param status       what it is now
 * @param brokerStatus the broker's own word for it (active, triggered, expired, ...)
 * @param legs         in rising order of trigger, as placed
 */
public record GttReport(String gttId, Status status, String brokerStatus, List<Leg> legs) {

	/**
	 * ACTIVE: waiting for its price. TRIGGERED: it fired and placed an order (see the legs). ENDED:
	 * gone without firing: deleted, expired after a year, cancelled, rejected or disabled by the
	 * broker. UNCLEAR: the broker cannot say how it ended: it lists it no more (then there are no legs), or
	 * it fired and the order it placed cannot be told. It is never taken as ENDED: its order may be there.
	 */
	public enum Status {
		ACTIVE, TRIGGERED, ENDED, UNCLEAR
	}

	/**
	 * One leg.
	 *
	 * @param fired       this leg's trigger was reached
	 * @param orderId     the order it placed; null if none was placed
	 * @param orderRefused the broker refused the order it tried to place, with {@code reason}
	 */
	public record Leg(BigDecimal trigger, BigDecimal limit, boolean fired, String orderId, boolean orderRefused,
			String reason) {}

	public GttReport {
		legs = List.copyOf(legs);
	}
}
