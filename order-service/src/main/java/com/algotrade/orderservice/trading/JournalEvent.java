package com.algotrade.orderservice.trading;

/**
 * Every line the order journal can hold. The journal stores {@link #name()}, so old rows keep
 * reading the same; renaming a value changes what the screens show for new rows only.
 */
public enum JournalEvent {

	// The plan
	PLAN_ACCEPTED, PLAN_REJECTED, PLAN_CHANGED, PLAN_CANCELLED, PLAN_FAILED, KILL_SWITCH,
	POSITION_OPENED, POSITION_CLOSED, ENTRY_FILLED_LATE, EXTRA_FILL, PARTIAL_FILL,
	EXIT_REQUESTED, EXIT_FAILED, CANCEL_REQUESTED, CHARGES, CHARGES_ADJUSTED,

	// One order at the broker
	ORDER_CREATED, ORDER_ACCEPTED, ORDER_OPEN, ORDER_FILLED, ORDER_CANCELLED, ORDER_REJECTED,
	ORDER_UNKNOWN, ORDER_CHANGED, ORDER_REPLACED, ORDER_NOT_FOUND, ORDER_MISSING, LOOKUP_FAILED,
	UPDATE_REFUSED, STOP_REJECTED, STOP_CANCELLED, TARGET_REJECTED, TARGET_CANCELLED,

	// Changing an open order
	CHANGE_REQUESTED, CHANGE_ACCEPTED, CHANGE_FAILED, CHANGE_UNKNOWN, CHANGE_AFTER_FILL,

	// GTT protection
	GTT_CREATED, GTT_NOT_PLACED, GTT_ACTIVE, GTT_CHANGED, GTT_TRIGGERED, GTT_ORDER_REFUSED,
	GTT_STOP_UNFILLED, GTT_REFUSED, GTT_PRICES_DIFFER, GTT_DELETE_REQUESTED, GTT_DELETED,
	GTT_ENDED, GTT_FOUND, GTT_NOT_FOUND, GTT_UNKNOWN,

	// Product conversion (MIS to CNC or NRML)
	CONVERT_REQUESTED, CONVERT_SENT, CONVERTED, CONVERT_FAILED, CONVERT_UNKNOWN, CONVERT_UNCERTAIN,
	CONVERT_DROPPED,

	// Expiry: a future or option settled by the exchange
	EXPIRY_SETTLED, EXPIRY_UNSETTLED, EXPIRY_NO_ORDER, EXPIRY_DELIVERED;

	/** The line written when an order moves to {@code status}. */
	public static JournalEvent orderMovedTo(OrderStatus status) {
		return switch (status) {
			case OPEN -> ORDER_OPEN;
			case FILLED -> ORDER_FILLED;
			case CANCELLED -> ORDER_CANCELLED;
			case REJECTED -> ORDER_REJECTED;
			case UNKNOWN -> ORDER_UNKNOWN;
			case PENDING_SEND -> throw new IllegalArgumentException("No order moves back to PENDING_SEND");
		};
	}
}
