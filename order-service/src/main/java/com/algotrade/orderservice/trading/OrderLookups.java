package com.algotrade.orderservice.trading;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.port.BrokerOrders;
import com.algotrade.orderservice.discipline.Check;

/**
 * What the broker says about an order: its updates (fills, cancels, rejects; in any order, possibly
 * repeated) and the lookups by tag that settle one sent with no answer. Only an order the broker
 * confirms it does not have is replaced.
 */
final class OrderLookups extends OrderPart {

	private static final Logger log = LoggerFactory.getLogger(OrderLookups.class);

	OrderLookups(OrderTools tools) {
		super(tools);
	}

	void applyUpdate(String brokerCode, long userId, BrokerOrderReport report) {
		locks.lock(userId);
		BrokerOrder order = report.tag() == null ? null : orders.findByTag(report.tag()).orElse(null);
		if (order == null && report.brokerOrderId() != null) {
			// No tag of ours: an order a GTT placed, known by the broker's id (or one placed on the broker's site).
			order = orders.findFirstByBrokerCodeAndBrokerOrderId(brokerCode, report.brokerOrderId()).orElse(null);
			if (order == null) {
				// Perhaps a GTT of ours just fired and this is its order: read the user's GTTs now.
				for (GttTrigger gtt : gtts.findByUserIdAndStateIn(userId, EnumSet.of(GttTrigger.State.ACTIVE))) {
					long id = gtt.getId();
					later(() -> protection.checkGttNow(id));
				}
				return;
			}
		}
		if (order == null || order.getUserId() != userId || !order.getBrokerCode().equals(brokerCode)) {
			log.warn("{} update for tag {} that is not ours; ignored", brokerCode, report.tag());
			return;
		}
		order.knownAs(report.brokerOrderId(), clock.instant());
		amendments.confirmChanges(order, report); // first: a filled entry then places the new stop and target
		noteProgress(order, report);
		lifecycle.apply(order, report.status(), report.fillPrice(), report.brokerStatus(), report.message());
	}

	/**
	 * What a report says beside the order's state: a stop's trigger was reached, or part of the order filled
	 * before the broker cancelled or rejected the rest. A part filled is not settled automatically: the units
	 * are a position at the broker (or are gone from it), so a person must look; what closes the position
	 * later is sent for the units left only.
	 */
	void noteProgress(BrokerOrder order, BrokerOrderReport report) {
		if (report.triggered() && order.triggered(clock.instant())) {
			journal.order(order, JournalEvent.ORDER_TRIGGERED, order.getRole() + " " + order.getTag() + " reached its trigger "
					+ order.getTriggerPrice() + " and is at the exchange now"
					+ (order.getLimitPrice() == null ? "." : ", limit " + order.getLimitPrice() + "."));
		}
		if (order.getStatus() != report.status() && report.isPartialFill(order.getQuantity())) {
			order.partlyFilled(report.filledQuantity(), clock.instant());
			journal.alert(order.getUserId(), order.getPlanId(), order.getId(), JournalEvent.PARTIAL_FILL, order.getRole() + " "
					+ order.getTag() + " filled " + report.filledQuantity() + " of " + order.getQuantity()
					+ " before it was " + report.status() + ": those units are open at the broker. Check them there.");
		}
	}

	void lookupNow(long orderId, boolean startup) {
		BrokerOrder snapshot = inTransaction(() -> orders.findById(orderId).orElse(null));
		if (snapshot == null || !(snapshot.getStatus() == OrderStatus.PENDING_SEND
				|| snapshot.getStatus() == OrderStatus.UNKNOWN
				|| (snapshot.getStatus() == OrderStatus.OPEN && snapshot.getCancelRequestedAt() != null))) {
			return;
		}
		Optional<BrokerOrderReport> found;
		try {
			BrokerOrders broker = orders(snapshot.getBrokerCode());
			found = snapshot.getGttId() != null && snapshot.getBrokerOrderId() != null
					? broker.findByBrokerOrderId(snapshot.getUserId(), snapshot.getBrokerOrderId())
					: broker.findByTag(snapshot.getUserId(), snapshot.getTag());
		} catch (RuntimeException e) {
			log.warn("Lookup of order {} by tag failed: {}", snapshot.getTag(), e.toString());
			inTransaction(() -> {
				BrokerOrder order = lockedOrder(orderId);
				order.lookedUp(clock.instant());
				order.lookupAt(clock.instant().plus(LOOKUP_RETRY), clock.instant());
				if (Duration.between(base(order), clock.instant()).compareTo(Duration.ofSeconds(60)) > 0) {
					journal.alert(order.getUserId(), order.getPlanId(), order.getId(), JournalEvent.LOOKUP_FAILED, "Order "
							+ order.getTag() + " is " + order.getStatus() + " and the broker cannot be asked: " + e.getMessage());
				}
				return null;
			});
			return;
		}
		inTransaction(() -> {
			BrokerOrder order = lockedOrder(orderId);
			Instant now = clock.instant();
			order.lookedUp(now);
			if (found.isPresent()) {
				BrokerOrderReport report = found.get();
				order.knownAs(report.brokerOrderId(), now);
				if (order.getStatus() == OrderStatus.OPEN && report.status() == OrderStatus.OPEN) {
					// Our cancel did not arrive and the order is still there: asking again is safe.
					order.cancelRequestedAgain(now);
					dispatcher.afterOpen(order);
				} else {
					noteProgress(order, report);
					lifecycle.apply(order, report.status(), report.fillPrice(), report.brokerStatus(), report.message());
				}
				return null;
			}
			if (order.getStatus() == OrderStatus.OPEN) {
				journal.alert(order.getUserId(), order.getPlanId(), order.getId(), JournalEvent.ORDER_MISSING,
						"The broker accepted " + order.getTag() + " but no longer lists it.");
				return null;
			}
			boolean certain = startup || order.getStatus() == OrderStatus.PENDING_SEND
					|| order.getLookups() >= LOOKUPS.size();
			if (!certain) {
				order.lookupAt(base(order).plus(LOOKUPS.get(order.getLookups())), now);
				return null;
			}
			neverArrived(order);
			return null;
		});
	}

	/** The broker confirms it has no such order: the send never arrived. */
	private void neverArrived(BrokerOrder order) {
		Instant now = clock.instant();
		order.moveTo(OrderStatus.REJECTED, null, "NOT_FOUND", "The broker has no order with tag " + order.getTag()
				+ ": the send never arrived.", now);
		journal.order(order, JournalEvent.ORDER_NOT_FOUND, order.getRole() + " " + order.getTag() + " never reached the broker.");
		TradePlan plan = plans.findById(order.getPlanId()).orElseThrow();
		if (order.getRole() == OrderRole.ENTRY) {
			lifecycle.onEntry(plan, order);
			return;
		}
		if (plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		boolean wanted = order.getRole() == OrderRole.EXIT ? plan.isExitRequested()
				: !plan.isExitRequested() && !plan.isConvertRequested();
		if (plan.isConvertRequested() && !plan.isExitRequested()) {
			conversion.convertIfClear(plan);
		} else if (wanted) {
			// Confirmed absent, so sending a new one cannot double it.
			journal.plan(plan, JournalEvent.ORDER_REPLACED, order.getRole() + " sent again: the first never arrived.");
			dispatcher.newOrder(plan, order.getRole(), order.getSide(), order.getType(), order.getLimitPrice(),
					order.getTriggerPrice(), order.options());
		} else if (plan.isExitRequested()) {
			lifecycle.exitIfClear(plan);
		}
	}
}
