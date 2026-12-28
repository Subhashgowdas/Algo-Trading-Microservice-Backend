package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.OrderRateGate;
import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.port.BrokerOrders;
import com.algotrade.orderservice.broker.port.OrderUpdates;
import com.algotrade.orderservice.charges.ChargesService;
import com.algotrade.orderservice.config.ProtectionProperties;
import com.algotrade.orderservice.config.StrategyProperties;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.StrategyDecision;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.PlanPrices;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccounts;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Owns every plan's orders from creation to final state, for any broker behind a
 * {@link BrokerOrders}. The rules that keep money safe:
 * <ul>
 *   <li><b>Stored before sent.</b> An order is saved as PENDING_SEND and committed before the
 *       broker is called, so a crash mid-send leaves a row the reconciler finds by tag.</li>
 *   <li><b>Never re-sent blindly.</b> A send with no trustworthy answer is UNKNOWN and looked up by
 *       tag at 2, 5, 15 and 30 seconds; only an order the broker confirms it does not have is
 *       replaced.</li>
 *   <li><b>Legal moves only.</b> Every answer and update passes {@link OrderStatus#canMoveTo};
 *       a refused one is journalled as an alert, never applied. Repeats are ignored.</li>
 *   <li><b>Never unprotected.</b> A refused or broker-cancelled stop closes the position at
 *       market.</li>
 *   <li><b>One at a time per user.</b> Every change locks the user's account row first.</li>
 *   <li><b>GTTs the same way.</b> A GTT (a plan's entry waiting at Zerodha, or an overnight
 *       position's stop and target as one two-leg GTT) is stored before it is sent and never re-sent
 *       blindly; with no tag, it is found by what it is. When it fires, the order it placed is ours
 *       by the broker's order id.</li>
 * </ul>
 * The work is done by its parts ({@link PlanLifecycle}, {@link OrderDispatcher}, {@link OrderLookups},
 * {@link OrderAmendments}, {@link ProductConversion}, {@link GttProtection}); this is their one door.
 * Broker calls happen outside database transactions. Work that follows a change (sending the
 * stop and target after an entry fill, cancelling the other leg after an exit) is queued and run
 * on the same thread after the change commits, so a paper fill that triggers more fills is
 * processed in order without deep recursion.
 */
@Component
public class OrderManager implements OrderUpdates {

	/** When an UNKNOWN order is looked up, after it was sent; not found after the last: it never arrived. */
	static final List<Duration> LOOKUPS = List.of(Duration.ofSeconds(2), Duration.ofSeconds(5),
			Duration.ofSeconds(15), Duration.ofSeconds(30));
	/** A lookup that failed (broker unreachable) is tried again after this. */
	static final Duration LOOKUP_RETRY = Duration.ofSeconds(60);

	private final OrderWork work;
	private final PlanLifecycle lifecycle;
	private final OrderDispatcher dispatcher;
	private final OrderLookups lookups;
	private final OrderAmendments amendments;
	private final ProductConversion conversion;
	private final GttProtection protection;
	private final StrategyLifecycle strategy;

	public OrderManager(BrokerRegistry brokers, TradePlanRepository plans, BrokerOrderRepository orders,
			OrderChangeRepository changes, GttTriggerRepository gtts, OptionStrategyRepository strategies,
			ProtectionProperties protectionSettings, StrategyProperties strategySettings, PaperAccounts accounts,
			AccountLocks locks, Journal journal, Clock clock, TransactionTemplate transactions, ChargesService charges,
			ApplicationEventPublisher events, OrderRateGate rateGate, ExpiryHours expiries) {
		this.work = new OrderWork(transactions);
		OrderTools tools = new OrderTools(brokers, plans, orders, changes, gtts, strategies, protectionSettings,
				strategySettings, accounts, locks, journal,
				clock, charges, events, work, rateGate, expiries);
		this.lifecycle = new PlanLifecycle(tools);
		this.dispatcher = new OrderDispatcher(tools);
		this.lookups = new OrderLookups(tools);
		this.amendments = new OrderAmendments(tools);
		this.conversion = new ProductConversion(tools);
		this.protection = new GttProtection(tools);
		this.strategy = new StrategyLifecycle(tools);
		for (OrderPart part : List.of(lifecycle, dispatcher, lookups, amendments, conversion, protection, strategy)) {
			part.wire(lifecycle, dispatcher, lookups, amendments, conversion, protection, strategy);
		}
	}

	// ================================================================ requests from traders

	/**
	 * Decides and stores a plan; an approved plan sets its money aside and sends its entry.
	 *
	 * @param clientKey the client's idempotency key: a plan already made with it is returned instead
	 * @param decider   the discipline engine's decision, made with the user's account locked (given the paper
	 *                  account on paper, null on a live broker)
	 * @return the plan's id
	 */
	public long submit(long userId, PlanRequest request, String clientKey, Function<PaperAccount, Decision> decider) {
		return submit(userId, request, clientKey, PlanFacts.NONE, decider);
	}

	/** @param facts what is known as the plan is made, kept on it */
	public long submit(long userId, PlanRequest request, String clientKey, PlanFacts facts,
			Function<PaperAccount, Decision> decider) {
		return lifecycle.submit(userId, request, clientKey, facts, decider);
	}

	/** Closes an open position: its stop and target are cancelled first, then the exit goes at market. */
	public void exit(long userId, long planId) {
		lifecycle.exit(userId, planId);
	}

	/**
	 * An intraday plan's time is up (AlgoTrade's exit before the broker's square-off): an open position
	 * is closed at market (stop and target cancelled first), a waiting entry is cancelled. Does nothing
	 * when that is already under way or the plan has moved on.
	 *
	 * @return whether anything was started
	 */
	public boolean squareOff(long userId, long planId) {
		return lifecycle.squareOff(userId, planId);
	}

	/**
	 * Converts an open position to another product (MIS to CNC or NRML to hold it overnight, or back).
	 * Its stop and target come off first, so none is left working in the old product; the conversion
	 * goes once they are gone, and they are placed again in the new product when it is done (or in the
	 * old one if the broker refuses). An unanswered conversion is never re-sent: the broker's positions
	 * tell whether it happened. Checking that the conversion is allowed is the caller's.
	 *
	 * @param margin what the position sets aside in {@code to}, given its plan and the paper account (null at a
	 *               live broker); asked under the user's lock, it refuses when the available margin is short
	 */
	public void convert(long userId, long planId, Product to, BiFunction<TradePlan, PaperAccount, BigDecimal> margin) {
		conversion.convert(userId, planId, to, margin);
	}

	/**
	 * Settles a conversion sent with no answer: the broker's positions show whether it happened.
	 * Called by the {@link Reconciler}; with {@code startup}, not finding it there is final.
	 */
	public void verifyConvert(long planId, boolean startup) {
		work.run(() -> conversion.verifyConvertNow(planId, startup));
	}

	/** A conversion asked for before a restart and not sent yet goes on (on start-up). */
	public void resumeConvert(long planId) {
		conversion.resumeConvert(planId);
	}

	// ================================================================ option strategies

	/** Decides the strategy under the user's lock and, approved, sends its bought legs ({@link StrategyLifecycle}). */
	StrategyLifecycle.Placed placeStrategy(long userId, StrategyDraft draft, String clientKey,
			Function<PaperAccount, StrategyDecision> decider) {
		return strategy.place(userId, draft, clientKey, decider);
	}

	void exitStrategy(long userId, long strategyId) {
		strategy.exit(userId, strategyId);
	}

	void changeStrategy(long userId, long strategyId, BigDecimal stopLoss, BigDecimal target) {
		strategy.change(userId, strategyId, stopLoss, target);
	}

	/** Its combined profit reached its stop-loss or target. */
	void strategyReached(long strategyId, ExitReason why, String message) {
		strategy.reached(strategyId, why, message);
	}

	/** Not whole in time, or a leg of it is still open after it was closed. */
	void strategyOverdue(long strategyId) {
		strategy.overdue(strategyId);
	}

	// ================================================================ expiry

	/**
	 * The exchange settled the plan's expired contract at {@code price}: the open position closes at what
	 * one unit is worth then (an option's intrinsic value, a future's price), with no order. Its money is
	 * released, the settlement charged ({@link ChargesService#settle}), and what still works at the broker
	 * cancelled. Refused before the contract stops trading. Everything about the contract comes from the
	 * plan's snapshot, never from the broker's list of the day.
	 *
	 * @param delivered settled by delivery or not; null: as the snapshot says (the trader's word counts only
	 *                  where it has no rule, and may not contradict one)
	 * @param manual    the trader typed the price (MCX, CDS, BCD, or when it could not be read); otherwise it
	 *                  must be verified
	 * @return false when the plan is no longer open (an automatic settlement does nothing then)
	 */
	public boolean settle(long userId, long planId, com.algotrade.orderservice.broker.model.SettlementPrice price,
			Boolean delivered, boolean manual) {
		return lifecycle.settle(userId, planId, price, delivered, manual);
	}

	/** A plan whose entry still waits when its contract stops trading is cancelled. @return whether anything was done */
	public boolean expireWaiting(long userId, long planId) {
		return lifecycle.expireWaiting(userId, planId);
	}

	/** Cancels a plan still waiting for its entry; it becomes CANCELLED when the broker confirms. */
	public void cancel(long userId, long planId) {
		lifecycle.cancel(userId, planId);
	}

	/**
	 * New prices for a plan (null: unchanged), reviewed with the user's account locked. While the
	 * entry waits, a new stop or target only changes the plan (they are placed when it fills); a new
	 * limit or trigger changes the entry order at the broker. Once open, the stop and target orders change at the
	 * broker. Each order's change is a row of its own ({@link OrderChange}); the plan takes its new
	 * prices only when the broker shows them. The same {@code clientKey} again changes nothing.
	 *
	 * @param lastPrice the instrument's last price, sent with a changed GTT (null: the one it was sent with)
	 * @param reviewer  the engine's checks of the change against the plan as it is now
	 */
	public void change(long userId, long planId, PlanPrices asked, String clientKey, BigDecimal lastPrice,
			Function<TradePlan, List<Check>> reviewer) {
		amendments.change(userId, planId, asked, clientKey, lastPrice, reviewer);
	}

	/**
	 * Settles a change whose outcome is not known (accepted but not yet seen, no answer, or cut
	 * short) by reading the order from the broker. Called by the {@link Reconciler}.
	 */
	public void verifyChange(long changeId) {
		work.run(() -> amendments.verifyNow(changeId));
	}

	/**
	 * The kill switch: cancels every entry still waiting, for one user on the bound side (at one broker,
	 * or at every broker when {@code brokerCode} is null). Positions keep their stops.
	 */
	public int cancelWaitingEntries(long userId, String brokerCode, String why) {
		return lifecycle.cancelWaitingEntries(userId, brokerCode, why);
	}

	/**
	 * Everyone who trades on the bound side (for the platform kill switch): not only those with an entry
	 * waiting now, because one being submitted this instant is not to be seen yet. Cancelling takes the
	 * trader's lock, so it waits for that submit and then finds its entry.
	 */
	public List<Long> traders() {
		return lifecycle.traders();
	}

	// ================================================================ from brokers

	/** A broker's update (fill, cancel, reject), in any order and possibly repeated. */
	@Override
	public void onUpdate(String brokerCode, long userId, BrokerOrderReport report) {
		// The broker's side: a paper fill is applied to paper's tables, a Zerodha one to live's; one
		// reported while the other side is bound is refused. One reported during a call we made is
		// handled after it, in order.
		ModeContext.run(TradingMode.of(brokerCode), () -> work.run(() -> work.inTransaction(() -> {
			lookups.applyUpdate(brokerCode, userId, report);
			return null;
		})));
	}

	/**
	 * Settles an order whose outcome is not known (or whose cancel is not confirmed) by asking the
	 * broker for it by tag. Called by the {@link Reconciler}.
	 *
	 * @param startup true while recovering after a restart: an order the broker does not have was
	 *                certainly never sent, so it is concluded at once
	 */
	public void lookup(long orderId, boolean startup) {
		work.run(() -> lookups.lookupNow(orderId, startup));
	}

	/**
	 * Settles a GTT: one whose send had no answer is looked for, an active one is read (it may have
	 * fired or ended), a delete not yet confirmed is sent again. Called by the {@link Reconciler}.
	 */
	public void checkGtt(long gttId) {
		work.run(() -> protection.checkGttNow(gttId));
	}

	/**
	 * A stop at its limit, or an exit, has not filled in time (the price moved past it): it is cancelled and
	 * the position closed at the price of then. Called by the {@link Reconciler}.
	 */
	public void overdue(long orderId) {
		lifecycle.overdue(orderId);
	}

	/**
	 * The stop of a position just opened is not at the broker in the time the trader's rules give it: the
	 * position is closed. Called by the {@link Reconciler}.
	 */
	public void stopOverdue(long planId) {
		lifecycle.stopOverdue(planId);
	}

	/** Charges the plan what holding it has cost since it was last charged (MTF interest and pledging). */
	public void chargeHolding(long planId) {
		lifecycle.chargeHolding(planId);
	}

	/** An exit asked for before a restart and not sent yet goes on (on start-up). */
	public void resumeExit(long planId) {
		lifecycle.resumeExit(planId);
	}

	public boolean isReady() {
		return work.isReady();
	}

	/** Recovery after start-up is done: new orders may be placed. */
	public void markReady() {
		work.markReady();
	}
}
