package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;
import com.algotrade.orderservice.broker.model.CancelRequest;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.model.Variety;

/**
 * Sends what is stored: an order saved as PENDING_SEND goes to the broker after its transaction
 * commits, and the broker's answer is applied (never re-sent blindly: no answer is UNKNOWN). A cancel
 * asked for goes once the order is open at the broker.
 */
final class OrderDispatcher extends OrderPart {

	OrderDispatcher(OrderTools tools) {
		super(tools);
	}

	/** @return the order stored to be sent; null when the plan's contract has stopped trading (nothing is stored) */
	BrokerOrder newOrder(TradePlan plan, OrderRole role, OrderSide side, OrderType type, BigDecimal limit,
			BigDecimal trigger, OrderOptions options) {
		if (expired(plan, role + " " + side + " " + type)) {
			return null;
		}
		int quantity = role == OrderRole.ENTRY ? plan.getQuantity() : openQuantity(plan);
		BrokerOrder order = orders.save(BrokerOrder.pending(plan, role, side, type, quantity, limit, trigger, options,
				clock.instant()));
		journal.order(order, JournalEvent.ORDER_CREATED, role + " " + side + " " + order.getQuantity() + " " + type
				+ " " + describe(options)
				+ (limit != null ? " limit " + limit : "") + (trigger != null ? " trigger " + trigger : "")
				+ ", tag " + order.getTag() + ".");
		long id = order.getId();
		later(() -> send(id));
		return order;
	}

	/** "CNC DAY", "MIS AMO IOC", "CNC ICEBERG 5 legs TTL 30 min": for the journal. */
	private static String describe(OrderOptions o) {
		StringBuilder text = new StringBuilder(o.product().name());
		if (o.variety() != Variety.REGULAR) {
			text.append(' ').append(o.variety());
		}
		if (o.icebergLegs() != null) {
			text.append(' ').append(o.icebergLegs()).append(" legs");
		}
		text.append(' ').append(o.validity());
		if (o.validityMinutes() != null) {
			text.append(' ').append(o.validityMinutes()).append(" min");
		}
		return text.toString();
	}

	private void send(long orderId) {
		BrokerOrder order = inTransaction(() -> {
			BrokerOrder found = lockedOrder(orderId);
			if (found == null || found.getStatus() != OrderStatus.PENDING_SEND) {
				return null;
			}
			if (found.getCancelRequestedAt() != null) {
				// Cancelled before it went out (e.g. the target, when the stop was refused): never send it.
				lifecycle.apply(found, OrderStatus.CANCELLED, null, null, "Cancelled before it was sent.");
				return null;
			}
			found.sending(clock.instant());
			return found;
		});
		if (order == null) {
			return;
		}
		OrderRequest request = new OrderRequest(order.getUserId(), order.getTag(), order.getInstrument(),
				order.getSide(), order.getType(), order.getQuantity(), order.getLimitPrice(), order.getTriggerPrice(),
				order.options());
		SendResult result = call(order.getBrokerCode(), order.getUserId(), orders -> orders.place(request));
		inTransaction(() -> {
			applySend(orderId, result);
			return null;
		});
	}

	private void sendCancel(long orderId) {
		BrokerOrder order = inTransaction(() -> {
			BrokerOrder found = lockedOrder(orderId);
			return found != null && found.getStatus() == OrderStatus.OPEN && found.getBrokerOrderId() != null ? found
					: null;
		});
		if (order == null) {
			return;
		}
		SendResult result = callCancel(order.getBrokerCode(), order.getUserId(),
				orders -> orders.cancel(new CancelRequest(order.getUserId(), order.getBrokerOrderId(), order.getVariety(),
						order.getBrokerStatus())));
		if (result instanceof SendResult.Rejected) {
			// Usually: it filled or was cancelled a moment ago. The broker's book says which.
			lookups.lookupNow(orderId, false);
		}
		// Accepted: the CANCELLED update follows. Unknown: the reconciler asks again after a while.
	}

	private void applySend(long orderId, SendResult result) {
		BrokerOrder order = lockedOrder(orderId);
		Instant now = clock.instant();
		switch (result) {
			case SendResult.Accepted accepted -> {
				order.knownAs(accepted.brokerOrderId(), now);
				if (order.getStatus() == OrderStatus.PENDING_SEND || order.getStatus() == OrderStatus.UNKNOWN) {
					order.moveTo(OrderStatus.OPEN, null, null, null, now);
					journal.order(order, JournalEvent.ORDER_ACCEPTED, "Accepted by the broker as " + accepted.brokerOrderId() + ".");
					afterOpen(order);
					lifecycle.opened(order);
				}
				// Already further on: the broker's update arrived before its answer.
			}
			case SendResult.Rejected rejected -> lifecycle.apply(order, OrderStatus.REJECTED, null, rejected.category().name(),
					rejected.message());
			case SendResult.Unknown unknown -> {
				if (order.moveTo(OrderStatus.UNKNOWN, null, null, unknown.detail(), now)) {
					order.lookupAt(base(order).plus(LOOKUPS.getFirst()), now);
					journal.order(order, JournalEvent.ORDER_UNKNOWN, "No answer from the broker (" + unknown.detail()
							+ "); checking by tag " + order.getTag() + ", never re-sending.");
				}
			}
		}
	}

	void requestCancel(BrokerOrder order) {
		if (order.getCancelRequestedAt() != null) {
			return;
		}
		order.cancelRequested(clock.instant());
		journal.order(order, JournalEvent.CANCEL_REQUESTED, order.getRole() + " " + order.getTag() + ": cancel asked for.");
		afterOpen(order);
	}

	/** An open order with a cancel waiting (asked for while its send was unsettled) is cancelled now. */
	void afterOpen(BrokerOrder order) {
		if (order.getStatus() == OrderStatus.OPEN && order.getCancelRequestedAt() != null
				&& order.getBrokerOrderId() != null) {
			long id = order.getId();
			later(() -> sendCancel(id));
		}
	}
}
