package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.GttReport;
import com.algotrade.orderservice.broker.model.GttRequest;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.GttOrders;
import com.algotrade.orderservice.discipline.PlanPrices;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * GTTs: a plan's entry waiting at the broker, or an overnight position's stop and target as one
 * two-leg GTT. Stored before sent and never re-sent blindly; with no answer it is found by what it is.
 * When one fires, the order it placed becomes the plan's, known by the broker's order id.
 */
final class GttProtection extends OrderPart {

	private static final Logger log = LoggerFactory.getLogger(GttProtection.class);

	GttProtection(OrderTools tools) {
		super(tools);
	}

	/** A delete not confirmed after this is sent again (deletes repeat harmlessly). */
	private static final Duration GTT_DELETE_CONFIRM = Duration.ofSeconds(5);

	/** GTTs with a change on its way (one at a time; the broker's GTT is then read to settle it). */
	private final Set<String> gttChanging = ConcurrentHashMap.newKeySet();

	/** @return the GTT stored to be sent; null when the plan's contract has stopped trading (nothing is stored) */
	GttTrigger newGtt(TradePlan plan, GttTrigger fresh) {
		if (expired(plan, "The " + fresh.getRole() + " GTT")) {
			return null;
		}
		GttTrigger gtt = gtts.save(fresh);
		journal.plan(plan, JournalEvent.GTT_CREATED, describe(gtt));
		long id = gtt.getId();
		later(() -> sendGtt(id));
		return gtt;
	}

	private static String describe(GttTrigger g) {
		if (g.getRole() == GttTrigger.Role.ENTRY) {
			return "Entry GTT: " + g.getSide() + " " + g.getQuantity() + " when the price reaches " + g.getTriggerPrice()
					+ ", limit " + g.getLimitPrice() + ".";
		}
		return "Stop and target as one GTT: " + g.getSide() + " " + g.getQuantity() + " at the stop "
				+ g.getTriggerPrice() + " (limit " + g.getLimitPrice() + ") or the target " + g.getTargetTrigger() + ".";
	}

	private void sendGtt(long gttId) {
		GttTrigger gtt = inTransaction(() -> {
			GttTrigger found = lockedGtt(gttId);
			if (found == null || found.getState() != GttTrigger.State.PENDING_SEND || found.getSentAt() != null) {
				return null;
			}
			if (found.getDeleteRequestedAt() != null) {
				// Deleted before it went out: never send it.
				found.deleted(clock.instant());
				TradePlan plan = plans.findById(found.getPlanId()).orElseThrow();
				journal.plan(plan, JournalEvent.GTT_DELETED, "Deleted before it was sent.");
				afterGttGone(found, plan, true);
				return null;
			}
			found.sending(clock.instant());
			return found;
		});
		if (gtt == null) {
			return;
		}
		GttRequest request = gtt.request();
		SendResult result = callGtt(gtt.getBrokerCode(), broker -> broker.placeGtt(request));
		inTransaction(() -> {
			applyGttSend(gttId, result);
			return null;
		});
	}

	private void applyGttSend(long gttId, SendResult result) {
		GttTrigger gtt = lockedGtt(gttId);
		TradePlan plan = plans.findById(gtt.getPlanId()).orElseThrow();
		Instant now = clock.instant();
		switch (result) {
			case SendResult.Accepted accepted -> {
				if (gtt.getState() == GttTrigger.State.PENDING_SEND || gtt.getState() == GttTrigger.State.UNKNOWN) {
					gtt.active(accepted.brokerOrderId(), now.plus(protectionSettings.gttCheckEvery()), now);
					journal.plan(plan, JournalEvent.GTT_ACTIVE, roleName(gtt) + " GTT is at the broker as " + accepted.brokerOrderId()
							+ ".");
					afterGttActive(gtt, plan);
				}
			}
			case SendResult.Rejected rejected -> {
				gtt.failed(rejected.message(), now);
				journal.plan(plan, JournalEvent.GTT_REFUSED, roleName(gtt) + " GTT was refused: " + rejected.message());
				afterGttFailed(gtt, plan);
			}
			case SendResult.Unknown unknown -> {
				gtt.unknown(unknown.detail(), base(gtt).plus(LOOKUPS.getFirst()), now);
				journal.plan(plan, JournalEvent.GTT_UNKNOWN, "No answer from the broker for the " + roleName(gtt).toLowerCase(
						java.util.Locale.ROOT) + " GTT (" + unknown.detail() + "); looking for it, never re-sending.");
			}
		}
	}

	/** The position it protects has its stop at the broker; a delete asked for while its send was unsettled goes now. */
	private void afterGttActive(GttTrigger gtt, TradePlan plan) {
		if (gtt.getRole() == GttTrigger.Role.PROTECT) {
			lifecycle.stopPlaced(plan);
		}
		if (gtt.getDeleteRequestedAt() != null) {
			long id = gtt.getId();
			later(() -> sendGttDelete(id));
		}
	}

	/** The GTT was never placed (refused, or it never arrived). */
	private void afterGttFailed(GttTrigger gtt, TradePlan plan) {
		Instant now = clock.instant();
		if (gtt.getRole() == GttTrigger.Role.ENTRY) {
			if (plan.getStatus() != PlanStatus.PENDING_ENTRY) {
				return;
			}
			if (gtt.getDeleteRequestedAt() != null) {
				plan.cancel(now);
				lifecycle.release(plan, BigDecimal.ZERO);
				journal.plan(plan, JournalEvent.PLAN_CANCELLED, "Cancelled before its GTT was placed.");
			} else {
				plan.failed("The entry GTT was not placed: " + gtt.getMessage(), now);
				lifecycle.release(plan, BigDecimal.ZERO);
				journal.plan(plan, JournalEvent.PLAN_FAILED, "The entry GTT was not placed: " + gtt.getMessage());
			}
			return;
		}
		if (plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		if (plan.isExitRequested()) {
			lifecycle.exitIfClear(plan);
			return;
		}
		if (plan.isConvertRequested()) {
			conversion.convertIfClear(plan);
			return;
		}
		journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.GTT_NOT_PLACED, "The stop and target GTT was not placed ("
				+ gtt.getMessage() + "): a stop and a target order for the day protect the position instead.");
		lifecycle.dayProtection(plan);
	}

	void checkGttNow(long gttId) {
		GttTrigger snapshot = inTransaction(() -> gtts.findById(gttId).orElse(null));
		if (snapshot == null || !snapshot.getState().isLive()) {
			return;
		}
		if (snapshot.getState() == GttTrigger.State.PENDING_SEND && snapshot.getSentAt() == null) {
			sendGtt(gttId); // stored, never sent (stopped before the send)
			return;
		}
		Optional<GttReport> found;
		try {
			GttOrders broker = gttBroker(snapshot.getBrokerCode())
					.orElseThrow(() -> new IllegalStateException("No GTT broker " + snapshot.getBrokerCode()));
			found = snapshot.getState() == GttTrigger.State.ACTIVE
					? broker.findGtt(snapshot.getUserId(), snapshot.getBrokerGttId())
					: broker.findLike(snapshot.request(), base(snapshot));
		} catch (RuntimeException e) {
			log.warn("Check of GTT {} failed: {}", gttId, e.toString());
			inTransaction(() -> {
				GttTrigger gtt = lockedGtt(gttId);
				gtt.checkAgainAt(clock.instant().plus(LOOKUP_RETRY), clock.instant());
				return null;
			});
			return;
		}
		inTransaction(() -> {
			GttTrigger gtt = lockedGtt(gttId);
			if (!gtt.getState().isLive()) {
				return null;
			}
			TradePlan plan = plans.findById(gtt.getPlanId()).orElseThrow();
			Instant now = clock.instant();
			if (gtt.getState() != GttTrigger.State.ACTIVE) {
				// Sent with no answer (or cut short mid-send): it may be at the broker.
				gtt.lookedFor(null, now);
				if (found.isPresent()) {
					gtt.active(found.get().gttId(), now.plus(protectionSettings.gttCheckEvery()), now);
					journal.plan(plan, JournalEvent.GTT_FOUND, roleName(gtt) + " GTT found at the broker as " + found.get().gttId()
							+ ".");
					afterGttActive(gtt, plan);
					applyGttReport(gtt, plan, found.get());
					return null;
				}
				if (gtt.getLookups() < LOOKUPS.size()) {
					gtt.checkAgainAt(base(gtt).plus(LOOKUPS.get(gtt.getLookups())), now);
					return null;
				}
				gtt.failed("The broker shows no such GTT: the send never arrived.", now);
				journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.GTT_NOT_FOUND, roleName(gtt) + " GTT was not found"
						+ " at the broker after " + LOOKUPS.getLast().toSeconds() + " s: taken as never placed. If one"
						+ " shows in the broker's GTT list, delete it there.");
				afterGttFailed(gtt, plan);
				return null;
			}
			if (found.isEmpty()) {
				boolean byUs = gtt.getDeleteRequestedAt() != null;
				if (byUs) {
					gtt.deleted(now);
				} else {
					gtt.ended("missing", "The broker no longer lists it.", now);
				}
				journal.plan(plan, byUs ? JournalEvent.GTT_DELETED : JournalEvent.GTT_ENDED, roleName(gtt) + " GTT "
						+ (byUs ? "deleted." : "is no longer listed by the broker."));
				afterGttGone(gtt, plan, byUs);
				return null;
			}
			applyGttReport(gtt, plan, found.get());
			return null;
		});
	}

	private void applyGttReport(GttTrigger gtt, TradePlan plan, GttReport report) {
		Instant now = clock.instant();
		switch (report.status()) {
			case ACTIVE -> {
				adoptBrokerPrices(gtt, plan, report);
				if (gtt.getDeleteRequestedAt() != null
						&& !now.isBefore(gtt.getDeleteRequestedAt().plus(GTT_DELETE_CONFIRM))) {
					long id = gtt.getId();
					later(() -> sendGttDelete(id)); // still there after our delete: asking again is safe
				}
				gtt.waiting(now.plus(protectionSettings.gttCheckEvery()), now);
			}
			case TRIGGERED -> fired(gtt, plan, report);
			case UNCLEAR -> unclear(gtt, plan, report);
			case ENDED -> {
				boolean byUs = gtt.getDeleteRequestedAt() != null;
				if (byUs) {
					gtt.deleted(now);
				} else {
					gtt.ended(report.brokerStatus(), "Ended at the broker: " + report.brokerStatus() + ".", now);
				}
				journal.plan(plan, byUs ? JournalEvent.GTT_DELETED : JournalEvent.GTT_ENDED, roleName(gtt) + " GTT "
						+ (byUs ? "deleted." : "ended at the broker (" + report.brokerStatus() + ")."));
				afterGttGone(gtt, plan, byUs);
			}
		}
	}

	/**
	 * The broker cannot say how the GTT ended. One we asked it to delete and that is gone is deleted. Otherwise it
	 * may have fired: placing the protection again could sell the position twice, so it is asked about again and
	 * the trader is told to look.
	 */
	private void unclear(GttTrigger gtt, TradePlan plan, GttReport report) {
		Instant now = clock.instant();
		if (gtt.getDeleteRequestedAt() != null && report.legs().isEmpty()) {
			gtt.deleted(now);
			journal.plan(plan, JournalEvent.GTT_DELETED, roleName(gtt) + " GTT deleted.");
			afterGttGone(gtt, plan, true);
			return;
		}
		if (gtt.unclear(now.plus(protectionSettings.gttCheckEvery()), now)) {
			journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.GTT_NOT_FOUND, roleName(gtt) + " GTT "
					+ gtt.getBrokerGttId() + (report.legs().isEmpty() ? " is no longer listed by the broker"
							: " fired, but the broker does not show the order it placed")
					+ ". Nothing is placed in its stead, because its order may be there: check the position and the"
					+ " orders at the broker, and close the plan here if the position is gone.");
		}
	}

	/** The GTT fired: the order it placed becomes one of the plan's orders, known by the broker's id. */
	private void fired(GttTrigger gtt, TradePlan plan, GttReport report) {
		Instant now = clock.instant();
		int index = -1;
		for (int i = 0; i < report.legs().size(); i++) {
			if (report.legs().get(i).fired()) {
				index = i;
				break;
			}
		}
		if (index < 0) {
			gtt.checkAgainAt(now.plus(protectionSettings.gttCheckEvery()), now); // fired, its order not shown yet
			return;
		}
		GttReport.Leg leg = report.legs().get(index);
		GttTrigger.Leg which = gtt.legAt(index);
		gtt.triggered(which, report.brokerStatus(), now);
		if (leg.orderRefused() || leg.orderId() == null) {
			legRefused(gtt, plan, which, leg.reason());
			return;
		}
		OrderRole role = switch (which) {
			case ENTRY -> OrderRole.ENTRY;
			case STOP -> OrderRole.STOP;
			case TARGET -> OrderRole.TARGET;
		};
		BigDecimal limit = leg.limit() != null ? leg.limit() : gtt.limitOf(which);
		BrokerOrder order = orders.save(BrokerOrder.fromGtt(plan, gtt, role, limit, leg.orderId(), now));
		journal.order(order, JournalEvent.GTT_TRIGGERED, "The GTT fired at " + leg.trigger() + " and placed " + role + " "
				+ order.getSide() + " " + order.getQuantity() + " LIMIT " + limit + " as " + leg.orderId() + ".");
		if (role != OrderRole.ENTRY && plan.getStatus() == PlanStatus.OPEN && plan.isConvertRequested()
				&& !plan.isExitRequested()) {
			// The price reached the stop or target as the GTT was being deleted: its order is kept.
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), JournalEvent.CONVERT_DROPPED, "The GTT fired while the"
					+ " position was being converted: the conversion is dropped and the " + role + " order works.");
			plan.convertEnded(now);
		}
		boolean wanted = role == OrderRole.ENTRY
				? plan.getStatus() == PlanStatus.PENDING_ENTRY && gtt.getDeleteRequestedAt() == null
				: plan.getStatus() == PlanStatus.OPEN && !plan.isExitRequested();
		if (!wanted) {
			dispatcher.requestCancel(order); // cancelled or being closed meanwhile: its order goes too
		}
		long id = order.getId();
		later(() -> refreshGttOrder(id));
	}

	private void legRefused(GttTrigger gtt, TradePlan plan, GttTrigger.Leg which, String reason) {
		Instant now = clock.instant();
		String why = reason == null || reason.isBlank() ? "no reason given" : reason;
		if (which == GttTrigger.Leg.ENTRY) {
			if (plan.getStatus() == PlanStatus.PENDING_ENTRY) {
				plan.failed("The GTT fired but the broker refused its order: " + why, now);
				lifecycle.release(plan, BigDecimal.ZERO);
				journal.plan(plan, JournalEvent.PLAN_FAILED, "The GTT fired but the broker refused its order: " + why);
			}
			return;
		}
		if (plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.GTT_ORDER_REFUSED, "The GTT's "
				+ which.name().toLowerCase(java.util.Locale.ROOT) + " fired but the broker refused its order (" + why
				+ "): closing the position at market.");
		if (plan.isExitRequested()) {
			lifecycle.exitIfClear(plan);
		} else {
			lifecycle.startExit(plan, ExitReason.NO_STOP);
		}
	}

	/** The order a GTT just placed, read at once (its fill may already be past). */
	private void refreshGttOrder(long orderId) {
		BrokerOrder snapshot = inTransaction(() -> orders.findById(orderId).orElse(null));
		if (snapshot == null || snapshot.getStatus() != OrderStatus.OPEN) {
			return;
		}
		Optional<BrokerOrderReport> found;
		try {
			found = orders(snapshot.getBrokerCode()).findByBrokerOrderId(snapshot.getUserId(), snapshot.getBrokerOrderId());
		} catch (RuntimeException e) {
			log.warn("Reading order {} placed by a GTT failed: {}; the order stream brings its news",
					snapshot.getBrokerOrderId(), e.toString());
			return;
		}
		found.ifPresent(report -> inTransaction(() -> {
			lookups.applyUpdate(snapshot.getBrokerCode(), snapshot.getUserId(), report);
			return null;
		}));
	}

	/** The GTT is gone without placing an order: deleted by us, or ended at the broker. */
	private void afterGttGone(GttTrigger gtt, TradePlan plan, boolean byUs) {
		Instant now = clock.instant();
		if (gtt.getRole() == GttTrigger.Role.ENTRY) {
			if (plan.getStatus() != PlanStatus.PENDING_ENTRY) {
				return;
			}
			if (byUs) {
				plan.cancel(now);
				lifecycle.release(plan, BigDecimal.ZERO);
				journal.plan(plan, JournalEvent.PLAN_CANCELLED, "Cancelled: its GTT was deleted.");
			} else {
				plan.failed("The entry GTT ended at the broker (" + gtt.getBrokerStatus() + ").", now);
				lifecycle.release(plan, BigDecimal.ZERO);
				journal.plan(plan, JournalEvent.PLAN_FAILED, "The entry GTT ended at the broker (" + gtt.getBrokerStatus() + ").");
			}
			return;
		}
		if (plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		if (plan.isExitRequested()) {
			lifecycle.exitIfClear(plan);
			return;
		}
		if (plan.isConvertRequested()) {
			conversion.convertIfClear(plan);
			return;
		}
		if (byUs) {
			return;
		}
		long ended = gtts.findByPlanIdOrderById(plan.getId()).stream()
				.filter(g -> g.getRole() == GttTrigger.Role.PROTECT
						&& (g.getState() == GttTrigger.State.ENDED || g.getState() == GttTrigger.State.FAILED))
				.count();
		if (ended > 1) {
			journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.GTT_ENDED, "The stop and target GTT ended at the broker"
					+ " again (" + gtt.getBrokerStatus() + "): a stop and a target order for the day protect the position"
					+ " instead.");
			lifecycle.dayProtection(plan);
		} else {
			journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.GTT_ENDED, "The stop and target GTT ended at the broker ("
					+ gtt.getBrokerStatus() + "): it is placed again.");
			lifecycle.protect(plan, plan.getEntryFillPrice());
		}
	}

	/**
	 * The broker's GTT shows other prices than ours (a change whose answer was lost, or one made on
	 * the broker's site): what the broker holds is what will happen, so the plan follows it.
	 */
	private void adoptBrokerPrices(GttTrigger gtt, TradePlan plan, GttReport report) {
		List<GttReport.Leg> legs = report.legs();
		boolean entry = gtt.getRole() == GttTrigger.Role.ENTRY;
		if (legs.size() != (entry ? 1 : 2)) {
			return;
		}
		int stopAt = entry || gtt.legAt(0) == GttTrigger.Leg.STOP ? 0 : 1;
		BigDecimal trigger = legs.get(stopAt).trigger();
		BigDecimal limit = legs.get(stopAt).limit();
		BigDecimal targetTrigger = entry ? null : legs.get(1 - stopAt).trigger();
		BigDecimal targetLimit = entry ? null : legs.get(1 - stopAt).limit();
		if (trigger == null || limit == null || (!entry && (targetTrigger == null || targetLimit == null))) {
			return;
		}
		if (same(trigger, gtt.getTriggerPrice()) && same(limit, gtt.getLimitPrice())
				&& same(targetTrigger, gtt.getTargetTrigger()) && same(targetLimit, gtt.getTargetLimit())) {
			return;
		}
		Instant now = clock.instant();
		gtt.repriced(trigger, limit, targetTrigger, targetLimit, gtt.getLastPrice(), now);
		journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.GTT_PRICES_DIFFER, "The broker's GTT shows other prices"
				+ " than AlgoTrade had (a change with no answer, or one made on the broker's site): the plan now follows"
				+ " the broker.");
		if (entry && plan.getStatus() == PlanStatus.PENDING_ENTRY) {
			lifecycle.changePlan(plan, new PlanPrices(trigger, null, null, null), now);
		} else if (!entry && plan.getStatus() == PlanStatus.OPEN) {
			lifecycle.changePlan(plan, PlanPrices.exits(trigger, targetTrigger), now);
		}
	}

	private static boolean same(BigDecimal a, BigDecimal b) {
		return a == null ? b == null : b != null && a.compareTo(b) == 0;
	}

	void requestGttDelete(GttTrigger gtt) {
		if (gtt.getDeleteRequestedAt() != null) {
			return;
		}
		gtt.deleteRequested(clock.instant());
		TradePlan plan = plans.findById(gtt.getPlanId()).orElseThrow();
		journal.plan(plan, JournalEvent.GTT_DELETE_REQUESTED, roleName(gtt) + " GTT: delete asked for.");
		if (gtt.getState() == GttTrigger.State.ACTIVE) {
			long id = gtt.getId();
			later(() -> sendGttDelete(id));
		}
		// Not sent yet: it never goes. Sent with no answer: deleted once found.
	}

	private void sendGttDelete(long gttId) {
		GttTrigger gtt = inTransaction(() -> {
			GttTrigger found = lockedGtt(gttId);
			return found != null && found.getState() == GttTrigger.State.ACTIVE && found.getBrokerGttId() != null
					? found : null;
		});
		if (gtt == null) {
			return;
		}
		SendResult result = callGtt(gtt.getBrokerCode(), broker -> broker.deleteGtt(gtt.getUserId(),
				gtt.getBrokerGttId()));
		switch (result) {
			case SendResult.Accepted _ -> inTransaction(() -> {
				GttTrigger found = lockedGtt(gttId);
				if (found.getState() == GttTrigger.State.ACTIVE) {
					found.deleted(clock.instant());
					TradePlan plan = plans.findById(found.getPlanId()).orElseThrow();
					journal.plan(plan, JournalEvent.GTT_DELETED, roleName(found) + " GTT deleted.");
					afterGttGone(found, plan, true);
				}
				return null;
			});
			case SendResult.Rejected _ -> checkGttNow(gttId); // usually: it fired a moment ago
			case SendResult.Unknown _ -> {
				// The next check reads it and asks again if it is still there.
			}
		}
	}

	boolean hasGttProtection(TradePlan plan) {
		return liveGtts(plan).stream().anyMatch(g -> g.getRole() == GttTrigger.Role.PROTECT);
	}

	/** The plan's live GTT of {@code role}, if it can be changed now. */
	GttTrigger changeableGtt(TradePlan plan, GttTrigger.Role role) {
		GttTrigger gtt = liveGtts(plan).stream().filter(g -> g.getRole() == role).findFirst().orElse(null);
		if (gtt == null || gtt.getState() != GttTrigger.State.ACTIVE || gtt.getBrokerGttId() == null) {
			throw new TradingException(TradingError.GTT_NOT_SETTLED, "The GTT is not active at the broker yet; try again in a"
					+ " moment.");
		}
		if (gtt.getDeleteRequestedAt() != null) {
			throw new TradingException(TradingError.GTT_DELETING, "The GTT is being deleted.");
		}
		return gtt;
	}

	void startGttChange(TradePlan plan, GttTrigger gtt, PlanPrices asked, BigDecimal lastPrice) {
		journal.plan(plan, JournalEvent.CHANGE_REQUESTED, roleName(gtt) + " GTT to "
				+ Stream.of(asked.entry() == null ? null : "entry " + asked.entry(), asked.stop() == null ? null
						: "stop " + asked.stop(), asked.target() == null ? null : "target " + asked.target())
						.filter(Objects::nonNull).collect(Collectors.joining(", ")) + ".");
		long id = gtt.getId();
		String key = gttKey(gtt);
		later(() -> {
			if (!gttChanging.add(key)) {
				return;
			}
			try {
				sendGttChange(id, asked, lastPrice);
			} finally {
				gttChanging.remove(key);
			}
		});
	}

	private void sendGttChange(long gttId, PlanPrices asked, BigDecimal lastPrice) {
		BigDecimal entry = asked.entry();
		BigDecimal stop = asked.stop();
		BigDecimal target = asked.target();
		record Sending(String brokerCode, String brokerGttId, GttRequest request, BigDecimal trigger, BigDecimal limit,
				BigDecimal targetTrigger, BigDecimal targetLimit, BigDecimal lastPrice) {}
		Sending sending = inTransaction(() -> {
			GttTrigger gtt = lockedGtt(gttId);
			TradePlan plan = plans.findById(gtt.getPlanId()).orElseThrow();
			if (gtt.getState() != GttTrigger.State.ACTIVE || gtt.getDeleteRequestedAt() != null) {
				journal.plan(plan, JournalEvent.CHANGE_FAILED, "The GTT is " + gtt.getState() + " now: the plan keeps its prices.");
				return null;
			}
			BigDecimal last = lastPrice != null ? lastPrice : gtt.getLastPrice();
			if (gtt.getRole() == GttTrigger.Role.ENTRY) {
				return new Sending(gtt.getBrokerCode(), gtt.getBrokerGttId(), gtt.requestWith(entry, entry, null, null,
						last), entry, entry, null, null, last);
			}
			BigDecimal trigger = stop != null ? stop : gtt.getTriggerPrice();
			BigDecimal limit = stop != null
					? beyond(plan, stop)
					: gtt.getLimitPrice();
			BigDecimal targetTrigger = target != null ? target : gtt.getTargetTrigger();
			BigDecimal targetLimit = target != null ? target : gtt.getTargetLimit();
			return new Sending(gtt.getBrokerCode(), gtt.getBrokerGttId(), gtt.requestWith(trigger, limit, targetTrigger,
					targetLimit, last), trigger, limit, targetTrigger, targetLimit, last);
		});
		if (sending == null) {
			return;
		}
		SendResult result = callGtt(sending.brokerCode(), broker -> broker.modifyGtt(sending.brokerGttId(),
				sending.request()));
		inTransaction(() -> {
			GttTrigger gtt = lockedGtt(gttId);
			TradePlan plan = plans.findById(gtt.getPlanId()).orElseThrow();
			Instant now = clock.instant();
			switch (result) {
				case SendResult.Accepted _ -> {
					gtt.repriced(sending.trigger(), sending.limit(), sending.targetTrigger(), sending.targetLimit(),
							sending.lastPrice(), now);
					journal.plan(plan, JournalEvent.GTT_CHANGED, describe(gtt));
					boolean entryGtt = gtt.getRole() == GttTrigger.Role.ENTRY;
					if (entryGtt && plan.getStatus() == PlanStatus.PENDING_ENTRY) {
						lifecycle.changePlan(plan, asked, now);
					} else if (!entryGtt && plan.getStatus() == PlanStatus.OPEN) {
						lifecycle.changePlan(plan, PlanPrices.exits(stop, target), now);
					}
				}
				case SendResult.Rejected rejected -> journal.plan(plan, JournalEvent.CHANGE_FAILED, "The broker refused the GTT"
						+ " change: " + rejected.message() + " The plan keeps its prices.");
				case SendResult.Unknown unknown -> {
					journal.plan(plan, JournalEvent.CHANGE_UNKNOWN, "No answer from the broker to the GTT change ("
							+ unknown.detail() + "); the GTT is read from the broker to see which prices it has.");
					gtt.checkAgainAt(now, now);
				}
			}
			return null;
		});
	}

	private static String roleName(GttTrigger gtt) {
		return gtt.getRole() == GttTrigger.Role.ENTRY ? "Entry" : "Stop and target";
	}

	/** Ids are counted per side: paper's GTT 5 and live's GTT 5 are different GTTs. */
	/** A change of one of this plan's GTTs is on its way to the broker. */
	boolean changing(long planId) {
		return gtts.findByPlanIdOrderById(planId).stream().anyMatch(g -> gttChanging.contains(gttKey(g)));
	}

	private static String gttKey(GttTrigger gtt) {
		return TradingMode.of(gtt.getBrokerCode()).name() + ":" + gtt.getId();
	}
}
