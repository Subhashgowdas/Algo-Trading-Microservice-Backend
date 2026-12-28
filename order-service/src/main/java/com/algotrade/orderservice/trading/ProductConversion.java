package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.model.ConvertRequest;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.PositionConversion;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;

/**
 * Converting an open position to another product (MIS to CNC or NRML to hold it overnight, or
 * back): its stop and target come off first, the conversion goes once, and they go back in the
 * product the broker settles on. One with no answer is settled from the broker's positions, never
 * re-sent.
 */
final class ProductConversion extends OrderPart {

	private static final Logger log = LoggerFactory.getLogger(ProductConversion.class);

	ProductConversion(OrderTools tools) {
		super(tools);
	}

	private static final java.time.ZoneId MARKET_ZONE = java.time.ZoneId.of("Asia/Kolkata");

	void convert(long userId, long planId, Product to, BiFunction<TradePlan, PaperAccount, BigDecimal> margin) {
		drive(() -> {
			locks.lock(userId);
			requireReady();
			TradePlan plan = find(userId, planId);
			if (!changes.findByPlanIdAndStateIn(planId, CHANGING).isEmpty()
					|| protection.changing(planId)) {
				throw new TradingException(TradingError.CHANGE_IN_PROGRESS, "A change of this plan is still on its way to the"
						+ " broker; wait for it.");
			}
			if (live(plan, PROTECTIVE).stream().anyMatch(o -> o.getGttId() != null)) {
				throw new TradingException(TradingError.GTT_FIRED, "The stop and target GTT has fired and its order is working;"
						+ " the position cannot be converted now.");
			}
			Product from = plan.getProduct();
			PaperAccount account = TradingMode.of(plan.getBrokerCode()) == TradingMode.PAPER ?
					 accounts.locked(userId) : null;
			plan.requestConvert(to, margin.apply(plan, account), clock.instant());
			journal.plan(plan, JournalEvent.CONVERT_REQUESTED, "Converting " + from + " to " + to + ": the stop and target come off"
					+ " first and go back in " + to + ".");
			live(plan, PROTECTIVE).forEach(dispatcher::requestCancel);
			liveGtts(plan).forEach(protection::requestGttDelete);
			convertIfClear(plan);
			return null;
		});
	}

	void resumeConvert(long planId) {
		Runnable task = () -> inTransaction(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan != null && plan.getStatus() == PlanStatus.OPEN && plan.isConvertRequested()
					&& !plan.isConvertSent()) {
				live(plan, PROTECTIVE).forEach(dispatcher::requestCancel);
				liveGtts(plan).forEach(protection::requestGttDelete);
				convertIfClear(plan);
			}
			return null;
		});
		work.run(task);
	}

	/** Sends the conversion once no stop or target is left at the broker. */
	void convertIfClear(TradePlan plan) {
		if (!plan.isConvertRequested() || plan.isConvertSent() || plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		if (!live(plan, PROTECTIVE).isEmpty() || !liveGtts(plan).isEmpty()) {
			return;
		}
		Instant now = clock.instant();
		plan.convertSending(now.plus(LOOKUPS.getFirst()), now);
		journal.plan(plan, JournalEvent.CONVERT_SENT, "Asking the broker to convert " + plan.getProduct() + " to "
				+ plan.getConvertTo() + ".");
		long id = plan.getId();
		later(() -> sendConvert(id));
	}

	private void sendConvert(long planId) {
		ConvertRequest request = inTransaction(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan == null || !plan.isConvertSent() || plan.getConvertLookups() > 0) {
				return null;
			}
			return new ConvertRequest(plan.getUserId(), plan.getInstrument(), plan.entrySide(), plan.getQuantity(),
					plan.getProduct(), plan.getConvertTo(), openedBeforeToday(plan));
		});
		if (request == null) {
			return;
		}
		TradePlan snapshot = inTransaction(() -> plans.findById(planId).orElseThrow());
		SendResult result = callPort(snapshot.getBrokerCode(), Broker::conversion,
				BrokerProfile.name(snapshot.getBrokerCode()) + " cannot convert positions.", ErrorCategory.REJECTED_BY_BROKER,
				conversion -> conversion.convert(request));
		inTransaction(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan == null || !plan.isConvertSent()) {
				return null;
			}
			switch (result) {
				case SendResult.Accepted _ -> convertDone(plan);
				case SendResult.Rejected rejected -> convertFailed(plan, "The broker refused the conversion: "
						+ rejected.message());
				case SendResult.Unknown unknown -> journal.plan(plan, JournalEvent.CONVERT_UNKNOWN, "No answer from the broker for"
						+ " the conversion (" + unknown.detail() + "); its positions will tell, never re-sending.");
			}
			return null;
		});
	}

	void verifyConvertNow(long planId, boolean startup) {
		TradePlan snapshot = inTransaction(() -> plans.findById(planId).orElse(null));
		if (snapshot == null || !snapshot.isConvertSent()) {
			return;
		}
		Optional<Integer> held;
		try {
			Optional<PositionConversion> conversion = brokers.find(snapshot.getBrokerCode()).flatMap(Broker::conversion);
			held = conversion.isEmpty() ? Optional.empty()
					: conversion.get().positionQuantity(snapshot.getUserId(), snapshot.getInstrument(), snapshot.getConvertTo());
		} catch (RuntimeException e) {
			log.warn("Reading positions for plan {} failed: {}", planId, e.toString());
			held = null;
		}
		Optional<Integer> found = held;
		inTransaction(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan == null || !plan.isConvertSent()) {
				return null;
			}
			Instant now = clock.instant();
			if (found == null || found.isEmpty()) {
				plan.convertCheckAt(now.plus(LOOKUP_RETRY), now);
				if (Duration.between(plan.getConvertSentAt(), now).compareTo(Duration.ofSeconds(60)) > 0) {
					journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.CONVERT_UNCERTAIN, "Whether the conversion to "
							+ plan.getConvertTo() + " happened cannot be read from the broker; the position has no stop"
							+ " or target meanwhile. Check it on the broker's site.");
				}
				return null;
			}
			int signed = plan.entrySide() == OrderSide.BUY ? found.get() : -found.get();
			if (signed >= plan.getQuantity()) {
				convertDone(plan);
				return null;
			}
			boolean certain = startup || plan.getConvertLookups() + 1 >= LOOKUPS.size();
			if (!certain) {
				plan.convertLookedUp(plan.getConvertSentAt().plus(LOOKUPS.get(plan.getConvertLookups() + 1)), now);
				return null;
			}
			convertFailed(plan, "The broker shows no " + plan.getConvertTo() + " position: the conversion did not"
					+ " happen.");
			return null;
		});
	}

	private void convertDone(TradePlan plan) {
		Product from = plan.getProduct();
		Instant now = clock.instant();
		BigDecimal more = plan.converted(now);
		if (more.signum() > 0) {
			events.publishEvent(new PlanMoney.Blocked(plan, more, now));
		} else if (more.signum() < 0) {
			events.publishEvent(new PlanMoney.Released(plan, more.negate(), BigDecimal.ZERO, now));
		}
		journal.plan(plan, JournalEvent.CONVERTED, "Converted from " + from + " to " + plan.getProduct() + ".");
		afterConvert(plan);
	}

	private void convertFailed(TradePlan plan, String why) {
		plan.convertEnded(clock.instant());
		journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.CONVERT_FAILED, (why.endsWith(".") ? why : why + ".") + " The stop and target go back in "
				+ plan.getProduct() + ".");
		afterConvert(plan);
	}

	/** The conversion settled: the position is protected again, or closed if that was asked meanwhile. */
	private void afterConvert(TradePlan plan) {
		if (plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		if (plan.isExitRequested()) {
			lifecycle.exitIfClear(plan);
		} else {
			lifecycle.protect(plan, plan.getEntryFillPrice());
		}
	}

	/** Zerodha books a position held from an earlier day as "overnight". */
	private boolean openedBeforeToday(TradePlan plan) {
		Instant midnight = clock.instant().atZone(MARKET_ZONE).toLocalDate().atStartOfDay(MARKET_ZONE).toInstant();
		return plan.getEntryFilledAt() != null && plan.getEntryFilledAt().isBefore(midnight);
	}
}
