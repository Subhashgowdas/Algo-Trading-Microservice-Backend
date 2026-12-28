package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.OrderRateGate;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.BrokerOrders;
import com.algotrade.orderservice.broker.port.GttOrders;
import com.algotrade.orderservice.charges.ChargesService;
import com.algotrade.orderservice.config.ProtectionProperties;
import com.algotrade.orderservice.config.StrategyProperties;
import com.algotrade.orderservice.paper.PaperAccounts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;

/**
 * What every part of the {@link OrderManager} shares: the stores, the user's lock taken before a row
 * changes, broker calls that never throw, and the {@link OrderWork} queue. The parts call each other
 * directly; the order manager wires them once, before any work runs.
 */
abstract sealed class OrderPart permits PlanLifecycle, OrderDispatcher, OrderLookups, OrderAmendments, ProductConversion, GttProtection,
		StrategyLifecycle {

	private static final Logger log = LoggerFactory.getLogger(OrderManager.class);

	static final List<Duration> LOOKUPS = OrderManager.LOOKUPS;
	static final Duration LOOKUP_RETRY = OrderManager.LOOKUP_RETRY;

	final BrokerRegistry brokers;
	final TradePlanRepository plans;
	final BrokerOrderRepository orders;
	final OrderChangeRepository changes;
	final GttTriggerRepository gtts;
	final OptionStrategyRepository strategies;
	final ProtectionProperties protectionSettings;
	final StrategyProperties strategySettings;
	final PaperAccounts accounts;
	final AccountLocks locks;
	final Journal journal;
	final Clock clock;
	final ChargesService charges;
	final ApplicationEventPublisher events;
	final OrderWork work;
	final OrderRateGate rateGate;
	final ExpiryHours expiries;

	PlanLifecycle lifecycle;
	OrderDispatcher dispatcher;
	OrderLookups lookups;
	OrderAmendments amendments;
	ProductConversion conversion;
	GttProtection protection;
	StrategyLifecycle strategy;

	OrderPart(OrderTools tools) {
		this.brokers = tools.brokers();
		this.plans = tools.plans();
		this.orders = tools.orders();
		this.changes = tools.changes();
		this.gtts = tools.gtts();
		this.strategies = tools.strategies();
		this.protectionSettings = tools.protectionSettings();
		this.strategySettings = tools.strategySettings();
		this.accounts = tools.accounts();
		this.locks = tools.locks();
		this.journal = tools.journal();
		this.clock = tools.clock();
		this.charges = tools.charges();
		this.events = tools.events();
		this.work = tools.work();
		this.rateGate = tools.rateGate();
		this.expiries = tools.expiries();
	}

	/** Each part reaches the others through these. */
	final void wire(PlanLifecycle lifecycle, OrderDispatcher dispatcher, OrderLookups lookups, OrderAmendments amendments, ProductConversion conversion, GttProtection protection,
			StrategyLifecycle strategy) {
		this.lifecycle = lifecycle;
		this.dispatcher = dispatcher;
		this.lookups = lookups;
		this.amendments = amendments;
		this.conversion = conversion;
		this.protection = protection;
		this.strategy = strategy;
	}

	<T> T drive(Supplier<T> body) {
		return work.drive(body);
	}

	<T> T inTransaction(Supplier<T> body) {
		return work.inTransaction(body);
	}

	void later(Runnable task) {
		work.later(task);
	}

	void requireReady() {
		work.requireReady();
	}

	static final Set<OrderStatus> LIVE = EnumSet.of(OrderStatus.PENDING_SEND, OrderStatus.OPEN,
			OrderStatus.UNKNOWN);

	static final Set<OrderRole> PROTECTIVE = EnumSet.of(OrderRole.STOP, OrderRole.TARGET);

	static final Set<OrderChange.State> CHANGING = EnumSet.of(OrderChange.State.SENT,
			OrderChange.State.ACCEPTED, OrderChange.State.UNKNOWN);

	static final Set<GttTrigger.State> LIVE_GTT = EnumSet.of(GttTrigger.State.PENDING_SEND,
			GttTrigger.State.UNKNOWN, GttTrigger.State.ACTIVE);

	/** The change, after taking its user's lock (null if it does not exist). */
	OrderChange lockedChange(long changeId) {
		Long userId = changes.userIdOf(changeId).orElse(null);
		if (userId == null) {
			return null;
		}
		locks.lock(userId);
		return changes.findById(changeId).orElseThrow();
	}

	/**
	 * Sends an order or a change, in its turn at the broker ({@link OrderRateGate}); a broker not
	 * switched on refuses (see {@link #callPort}). One that would wait too long for its turn is refused
	 * RATE_LIMITED without being sent.
	 */
	SendResult call(String brokerCode, long userId, Function<BrokerOrders, SendResult> send) {
		Optional<BrokerProfile> profile = brokers.profile(brokerCode);
		if (profile.isPresent() && !rateGate.pass(brokerCode, userId, profile.get().ordersPerSecond())) {
			log.warn("Order rate gate refused a send to {} for user {}", brokerCode, userId);
			return new SendResult.Rejected(ErrorCategory.RATE_LIMITED, "Too many orders to " + brokerCode
					+ " at once: this one was not sent. Try again in a moment.");
		}
		return callOrders(brokerCode, send);
	}

	/**
	 * Sends a cancel, in its turn at a real broker. A simulated one has no limit to protect, and stopping
	 * should not wait: only its new orders and changes keep the pace they would have live.
	 */
	SendResult callCancel(String brokerCode, long userId, Function<BrokerOrders, SendResult> cancel) {
		boolean simulated = brokers.profile(brokerCode).map(BrokerProfile::simulated).orElse(false);
		return simulated ? callOrders(brokerCode, cancel) : call(brokerCode, userId, cancel);
	}

	private SendResult callOrders(String brokerCode, Function<BrokerOrders, SendResult> send) {
		return callPort(brokerCode, b -> Optional.of(b.orders()), "No connection to " + brokerCode + ".",
				ErrorCategory.BROKER_DOWN, send);
	}

	/**
	 * Calls one of a broker's ports. A broker not switched on, or without that port, refuses; one that
	 * throws is UNKNOWN (never retried).
	 */
	<P> SendResult callPort(String brokerCode, Function<Broker, Optional<P>> port, String missing,
			ErrorCategory missingAs, Function<P, SendResult> send) {
		Optional<P> target = brokers.find(brokerCode).flatMap(port);
		if (target.isEmpty()) {
			return new SendResult.Rejected(missingAs, missing);
		}
		try {
			return send.apply(target.get());
		} catch (RuntimeException e) {
			log.error("{} failed during a send; treating the outcome as unknown", brokerCode, e);
			return new SendResult.Unknown(e.getClass().getSimpleName() + ": " + e.getMessage());
		}
	}

	/** The broker's orders, for a lookup; a broker not switched on is a bug here (its orders exist). */
	BrokerOrders orders(String brokerCode) {
		return brokers.find(brokerCode).map(Broker::orders)
				.orElseThrow(() -> new IllegalStateException("No broker " + brokerCode));
	}

	/** How many times the broker lets one order be changed. */
	int maxModifications(String brokerCode) {
		return brokers.profile(brokerCode).map(BrokerProfile::maxModifications).orElse(0);
	}

	/** The plan, after taking its user's lock (null if it does not exist). */
	TradePlan lockedPlan(long planId) {
		TradePlan plan = plans.findById(planId).orElse(null);
		if (plan == null) {
			return null;
		}
		locks.lock(plan.getUserId());
		return plans.findById(planId).orElseThrow();
	}

	/** Calls the broker's GTTs; none refuses, one that throws is UNKNOWN (never retried). */
	SendResult callGtt(String brokerCode, Function<GttOrders, SendResult> send) {
		return callPort(brokerCode, Broker::gtt, brokerCode + " has no GTTs here.", ErrorCategory.BROKER_DOWN, send);
	}

	Optional<GttOrders> gttBroker(String brokerCode) {
		return brokers.find(brokerCode).flatMap(Broker::gtt);
	}

	List<GttTrigger> liveGtts(TradePlan plan) {
		return gtts.findByPlanIdAndStateIn(plan.getId(), LIVE_GTT);
	}

	/** The GTT, after taking its user's lock (null if it does not exist). */
	GttTrigger lockedGtt(long gttId) {
		Long userId = gtts.userIdOf(gttId).orElse(null);
		if (userId == null) {
			return null;
		}
		locks.lock(userId);
		return gtts.findById(gttId).orElseThrow();
	}

	static Instant base(GttTrigger gtt) {
		return gtt.getSentAt() != null ? gtt.getSentAt() : gtt.getCreatedAt();
	}

	List<BrokerOrder> live(TradePlan plan, Set<OrderRole> roles) {
		return orders.findByPlanIdAndStatusIn(plan.getId(), LIVE).stream().filter(o -> roles.contains(o.getRole()))
				.toList();
	}

	/** What of the position is still open: less what a closing order filled before the broker cancelled its rest. */
	int openQuantity(TradePlan plan) {
		int closed = orders.findByPlanIdOrderById(plan.getId()).stream()
				.filter(o -> o.getRole() != OrderRole.ENTRY && o.getStatus() != OrderStatus.FILLED)
				.mapToInt(BrokerOrder::getFilledQuantity).sum();
		return plan.getQuantity() - closed;
	}

	/** How the broker takes the plan's stop: SL_M, or SL with a limit where its exchange takes no SL_M. */
	OrderType stopType(TradePlan plan) {
		return brokers.find(plan.getBrokerCode()).map(b -> b.rules().stopType(plan.getInstrument())).orElse(OrderType.SL_M);
	}

	/** The limit of a stop order of {@code type} at {@code stop}: a little beyond it, null for SL_M. */
	BigDecimal stopLimit(TradePlan plan, OrderType type, BigDecimal stop) {
		return type == OrderType.SL ? beyond(plan, stop) : null;
	}

	/** A limit a little beyond {@code price}, so an order closing the plan's position fills in a fast move. */
	BigDecimal beyond(TradePlan plan, BigDecimal price) {
		return ProtectedPrice.beyond(price, plan.entrySide().opposite(), protectionSettings.limitPercent(), plan.getTickSize());
	}

	/** The order, after taking its user's lock (null if it does not exist). */
	BrokerOrder lockedOrder(long orderId) {
		Long userId = orders.userIdOf(orderId).orElse(null);
		if (userId == null) {
			return null;
		}
		locks.lock(userId);
		return orders.findById(orderId).orElseThrow();
	}

	/**
	 * Whether nothing may be sent for the plan any more: its contract stopped trading at expiry (the
	 * broker would refuse it, and a refused stop or exit would only be placed again). Journalled once
	 * per refusal, as an alert: the position is settled at expiry instead.
	 */
	boolean expired(TradePlan plan, String what) {
		if (!expiries.stopped(plan, clock.instant())) {
			return false;
		}
		journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.EXPIRY_NO_ORDER, what + " not sent: "
				+ plan.getInstrument() + " stopped trading at its expiry; the position is settled at the exchange's price.");
		return true;
	}

	TradePlan find(long userId, long planId) {
		return plans.findByIdAndUserId(planId, userId)
				.orElseThrow(() -> new TradingException(TradingError.PLAN_NOT_FOUND, "No plan " + planId));
	}

	static Instant base(BrokerOrder order) {
		return order.getSentAt() != null ? order.getSentAt() : order.getCreatedAt();
	}
}
