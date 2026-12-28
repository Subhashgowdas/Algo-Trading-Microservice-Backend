package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.ModifyRequest;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanPrices;

/**
 * New prices for a waiting or open plan: each order's change is a row of its own, sent once, and the
 * plan takes its new prices only when the broker shows them. A plan protected by a GTT changes it
 * through {@link GttProtection}.
 */
final class OrderAmendments extends OrderPart {

	private static final Logger log = LoggerFactory.getLogger(OrderAmendments.class);

	OrderAmendments(OrderTools tools) {
		super(tools);
	}

	void change(long userId, long planId, PlanPrices asked, String clientKey, BigDecimal lastPrice,
			Function<TradePlan, List<Check>> reviewer) {
		drive(() -> {
			locks.lock(userId);
			if (!changes.findByUserIdAndClientKey(userId, clientKey).isEmpty()) {
				return null;
			}
			requireReady();
			TradePlan plan = find(userId, planId);
			if (plan.isExitRequested()
					|| (plan.getStatus() != PlanStatus.PENDING_ENTRY && plan.getStatus() != PlanStatus.OPEN)) {
				throw new TradingException(TradingError.NOT_CHANGEABLE, "Only a waiting or open plan can be changed; this one is "
						+ (plan.isExitRequested() ? "being closed" : plan.getStatus()) + ".");
			}
			if (plan.isConvertRequested()) {
				throw new TradingException(TradingError.CONVERT_IN_PROGRESS, "The position is being converted to "
						+ plan.getConvertTo() + "; its stop and target can change once that is done.");
			}
			if (!changes.findByPlanIdAndStateIn(planId, CHANGING).isEmpty()
					|| protection.changing(planId)) {
				throw new TradingException(TradingError.CHANGE_IN_PROGRESS, "A change of this plan is still on its way to the"
						+ " broker; wait for it.");
			}
			if (asked.movesEntry() && plan.getStatus() == PlanStatus.OPEN) {
				throw new TradingException(TradingError.ENTRY_FILLED, "The entry has filled: only the stop and target can change.");
			}
			hasSuchPrices(plan.getEntryType(), asked);
			PlanPrices changed = asked.changesTo(plan.prices());
			if (changed.isEmpty()) {
				throw new TradingException(TradingError.NOTHING_TO_CHANGE, "These are the prices the plan already has.");
			}
			List<Check> failed = reviewer.apply(plan).stream().filter(c -> !c.passed()).toList();
			if (!failed.isEmpty()) {
				throw new TradingException(TradingError.CHANGE_REFUSED,
						failed.stream().map(Check::message).collect(Collectors.joining(" ")));
			}
			Instant now = clock.instant();
			if (plan.getStatus() == PlanStatus.PENDING_ENTRY) {
				if (!changed.movesEntry()) {
					lifecycle.changePlan(plan, changed, now); // placed with these prices when the entry fills
				} else if (plan.isGttEntry()) {
					protection.startGttChange(plan, protection.changeableGtt(plan, GttTrigger.Role.ENTRY), changed, lastPrice);
				} else {
					startChange(modifiable(plan, OrderRole.ENTRY), clientKey, changed.entry(), changed.trigger(), changed, now);
				}
				return null;
			}
			if (orders.findByPlanIdAndStatusIn(planId, LIVE).stream().anyMatch(o -> o.getGttId() != null)) {
				throw new TradingException(TradingError.GTT_FIRED, "The GTT has fired and its order is at the exchange;"
						+ " it cannot be changed now. Exit instead if needed.");
			}
			if (protection.hasGttProtection(plan)) {
				protection.startGttChange(plan, protection.changeableGtt(plan, GttTrigger.Role.PROTECT), changed, lastPrice);
				return null;
			}
			// Both orders must be changeable before either is sent.
			BrokerOrder stopOrder = changed.stop() == null ? null : modifiable(plan, OrderRole.STOP);
			BrokerOrder targetOrder = changed.target() == null ? null : modifiable(plan, OrderRole.TARGET);
			if (stopOrder != null) {
				startChange(stopOrder, clientKey, stopLimit(plan, stopOrder.getType(), changed.stop()), changed.stop(),
						PlanPrices.exits(changed.stop(), null), now);
			}
			if (targetOrder != null) {
				startChange(targetOrder, clientKey, changed.target(), null, PlanPrices.exits(null, changed.target()), now);
			}
			return null;
		});
	}

	/** Refuses a new price the entry's type does not have. */
	private static void hasSuchPrices(EntryType type, PlanPrices asked) {
		if (asked.movesEntry() && !type.waits()) {
			throw new TradingException(TradingError.MARKET_ENTRY, "A market entry has no price to change.");
		}
		if (asked.entry() != null && !type.hasLimit() || asked.trigger() != null && !type.hasTrigger()) {
			throw new TradingException(TradingError.INVALID_CHOICES, type.hasLimit() ? "A limit entry has no trigger to change."
					: "An SL-M entry has no limit to change, only its trigger.");
		}
	}

	/** The live order of {@code role}, if it can be changed now. */
	private BrokerOrder modifiable(TradePlan plan, OrderRole role) {
		String what = role.name().toLowerCase(Locale.ROOT);
		BrokerOrder order = live(plan, EnumSet.of(role)).stream().findFirst().orElse(null);
		if (order == null || order.getStatus() != OrderStatus.OPEN || order.getBrokerOrderId() == null) {
			throw new TradingException(TradingError.ORDER_NOT_SETTLED, "The " + what + " order is not open at the broker yet;"
					+ " try again in a moment.");
		}
		if (order.getCancelRequestedAt() != null) {
			throw new TradingException(TradingError.ORDER_CANCELLING, "The " + what + " order is being cancelled.");
		}
		if (order.getVariety() == Variety.ICEBERG) {
			throw new TradingException(TradingError.ICEBERG_NOT_CHANGEABLE, "An iceberg entry cannot be changed: its legs are"
					+ " separate orders at the exchange. Cancel it and plan again.");
		}
		int limit = maxModifications(order.getBrokerCode());
		if (order.getModifyCount() >= limit) {
			throw new TradingException(TradingError.MODIFY_LIMIT, "The " + what + " order has been changed "
					+ limit + " times, the most the broker allows."
					+ (role == OrderRole.ENTRY ? " Cancel the plan and plan again." : ""));
		}
		return order;
	}

	private void startChange(BrokerOrder order, String clientKey, BigDecimal limit, BigDecimal trigger,
			PlanPrices planPrices, Instant now) {
		OrderChange change = changes.save(OrderChange.of(order, clientKey, limit, trigger, planPrices, now));
		order.changeRequested(now);
		journal.order(order, JournalEvent.CHANGE_REQUESTED, order.getRole() + " " + order.getTag() + " to "
				+ named(limit, trigger) + ".");
		long id = change.getId();
		later(() -> sendModify(id));
	}

	/** "price 101, trigger 100": the prices an order takes, for the journal. */
	private static String named(BigDecimal limit, BigDecimal trigger) {
		return Stream.of(limit == null ? null : "price " + limit, trigger == null ? null : "trigger " + trigger)
				.filter(Objects::nonNull).collect(Collectors.joining(", "));
	}

	private void sendModify(long changeId) {
		record Sending(String brokerCode, ModifyRequest request) {}
		Sending sending = inTransaction(() -> {
			OrderChange change = lockedChange(changeId);
			if (change == null || change.getState() != OrderChange.State.SENT) {
				return null;
			}
			BrokerOrder order = orders.findById(change.getOrderId()).orElseThrow();
			if (order.getStatus() != OrderStatus.OPEN) {
				changeFailed(change, order, "The order is " + order.getStatus() + " now.");
				return null;
			}
			return new Sending(order.getBrokerCode(), new ModifyRequest(order.getUserId(), order.getBrokerOrderId(),
					order.getVariety(), order.getBrokerStatus(), order.getType(), order.getQuantity(),
					change.getNewLimitPrice() != null ? change.getNewLimitPrice() : order.getLimitPrice(),
					change.getNewTriggerPrice() != null ? change.getNewTriggerPrice() : order.getTriggerPrice()));
		});
		if (sending == null) {
			return;
		}
		SendResult result = call(sending.brokerCode(), sending.request().userId(), orders -> orders.modify(sending.request()));
		inTransaction(() -> {
			OrderChange change = lockedChange(changeId);
			BrokerOrder order = orders.findById(change.getOrderId()).orElseThrow();
			Instant now = clock.instant();
			switch (result) {
				case SendResult.Accepted _ -> {
					order.modifySent(now);
					change.accepted(now);
					journal.order(order, JournalEvent.CHANGE_ACCEPTED, order.getRole() + " " + order.getTag()
							+ ": the broker took the change; waiting to see it in its order book.");
					later(() -> verifyNow(changeId));
				}
				case SendResult.Rejected rejected -> changeFailed(change, order, rejected.message());
				case SendResult.Unknown unknown -> {
					order.modifySent(now);
					change.unknown(unknown.detail(), change.getCreatedAt().plus(LOOKUPS.getFirst()), now);
					journal.order(order, JournalEvent.CHANGE_UNKNOWN, "No answer from the broker to the change of " + order.getTag()
							+ " (" + unknown.detail() + "); checking its order book, never re-sending.");
				}
			}
			return null;
		});
	}

	void verifyNow(long changeId) {
		OrderChange snapshot = inTransaction(() -> changes.findById(changeId).orElse(null));
		if (snapshot == null || snapshot.getState().isSettled()) {
			return;
		}
		BrokerOrder order0 = inTransaction(() -> orders.findById(snapshot.getOrderId()).orElseThrow());
		Optional<BrokerOrderReport> found;
		try {
			found = orders(order0.getBrokerCode()).findByTag(order0.getUserId(), order0.getTag());
		} catch (RuntimeException e) {
			log.warn("Checking change {} of order {} failed: {}", changeId, order0.getTag(), e.toString());
			inTransaction(() -> {
				OrderChange change = lockedChange(changeId);
				change.lookedUp(clock.instant().plus(LOOKUP_RETRY), clock.instant());
				return null;
			});
			return;
		}
		inTransaction(() -> {
			OrderChange change = lockedChange(changeId);
			if (change.getState().isSettled()) {
				return null;
			}
			BrokerOrder order = orders.findById(change.getOrderId()).orElseThrow();
			if (found.isPresent()) {
				BrokerOrderReport report = found.get();
				order.knownAs(report.brokerOrderId(), clock.instant());
				if (change.shownIn(report.limitPrice(), report.triggerPrice())) {
					changeDone(change, order); // before the fill below, so a filled entry places the new stop
				}
				lookups.noteProgress(order, report);
				lifecycle.apply(order, report.status(), report.fillPrice(), report.brokerStatus(), report.message());
				if (change.getState().isSettled()) {
					return null;
				}
				if (report.status() != OrderStatus.OPEN) {
					changeFailed(change, order, "The order was " + report.status() + " before the change applied.");
					return null;
				}
			}
			int looked = change.getLookups();
			if (looked >= LOOKUPS.size()) {
				changeFailed(change, order, found.isEmpty() ? "The broker no longer lists the order."
						: "The broker still shows the old price: the change did not apply.");
				return null;
			}
			change.lookedUp(change.getCreatedAt().plus(LOOKUPS.get(looked)), clock.instant());
			return null;
		});
	}

	/** An update from the broker that shows a change's new prices confirms it. */
	void confirmChanges(BrokerOrder order, BrokerOrderReport report) {
		if (order.getChangeRequestedAt() == null) {
			return;
		}
		for (OrderChange change : changes.findByOrderIdAndStateIn(order.getId(), CHANGING)) {
			if (change.shownIn(report.limitPrice(), report.triggerPrice())) {
				changeDone(change, order);
			}
		}
	}

	private void changeDone(OrderChange change, BrokerOrder order) {
		Instant now = clock.instant();
		if (change.getState() == OrderChange.State.SENT) {
			order.modifySent(now); // cut short before its answer was stored, yet it arrived
		}
		order.repriced(change.getNewLimitPrice(), change.getNewTriggerPrice(), now);
		change.done(now);
		journal.order(order, JournalEvent.ORDER_CHANGED, order.getRole() + " " + order.getTag() + " now at "
				+ named(change.getNewLimitPrice(), change.getNewTriggerPrice())
				+ " (" + order.getModifyCount() + " of " + maxModifications(order.getBrokerCode()) + " changes).");
		TradePlan plan = plans.findById(change.getPlanId()).orElseThrow();
		boolean stillFor = order.getRole() == OrderRole.ENTRY ? plan.getStatus() == PlanStatus.PENDING_ENTRY
				: plan.getStatus() == PlanStatus.OPEN;
		if (stillFor) {
			lifecycle.changePlan(plan, change.planPrices(), now);
		} else if (order.getRole() == OrderRole.ENTRY && plan.getStatus() == PlanStatus.OPEN
				&& (change.getPlanStopPrice() != null || change.getPlanTargetPrice() != null)) {
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), JournalEvent.CHANGE_AFTER_FILL, "The entry filled before"
					+ " its change was confirmed: the stop and target stayed at " + plan.getStopPrice() + " and "
					+ plan.getTargetPrice() + ". Change them again if needed.");
		}
	}

	private void changeFailed(OrderChange change, BrokerOrder order, String why) {
		Instant now = clock.instant();
		change.failed(why, now);
		order.changeSettled(now);
		journal.order(order, JournalEvent.CHANGE_FAILED, order.getRole() + " " + order.getTag() + " kept its price: " + why);
	}
}
