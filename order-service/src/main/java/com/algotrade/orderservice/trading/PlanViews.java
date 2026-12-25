package com.algotrade.orderservice.trading;

import java.util.Optional;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.trading.TradingDtos.PlanView;

/**
 * A user's plan and its view. Services that reach the {@link OrderManager} carry no transaction (an
 * order must be committed before the broker is called), so they read through {@link #reading}: a
 * short transaction of its own. A read made in one scope with the manager's work would be served
 * from that scope's persistence context, as it was before the work ran.
 */
@Component
class PlanViews {

	private final TradePlanRepository plans;
	private final BrokerOrderRepository orders;
	private final GttTriggerRepository gtts;
	private final TransactionTemplate read;

	PlanViews(TradePlanRepository plans, BrokerOrderRepository orders, GttTriggerRepository gtts,
			PlatformTransactionManager transactionManager) {
		this.plans = plans;
		this.orders = orders;
		this.gtts = gtts;
		this.read = new TransactionTemplate(transactionManager);
		this.read.setReadOnly(true);
	}

	/** {@code work} in a short read-only transaction of its own. */
	<T> T reading(Supplier<T> work) {
		return read.execute(status -> work.get());
	}

	/** The user's plan, or 404 PLAN_NOT_FOUND (in the caller's transaction). */
	TradePlan find(long userId, long planId) {
		return plans.findByIdAndUserId(planId, userId)
				.orElseThrow(() -> new TradingException(TradingError.PLAN_NOT_FOUND, "No plan " + planId));
	}

	/** The user's plan, read in a transaction of its own. */
	TradePlan read(long userId, long planId) {
		return reading(() -> find(userId, planId));
	}

	/** The plan with its orders and GTTs (in the caller's transaction). */
	PlanView view(TradePlan plan) {
		return PlanView.of(plan, orders.findByPlanIdOrderById(plan.getId()), gtts.findByPlanIdOrderById(plan.getId()));
	}

	/** The plan already made with this client key, if any. */
	Optional<PlanView> placed(long userId, String clientKey) {
		return clientKey == null ? Optional.empty()
				: reading(() -> plans.findByUserIdAndClientKey(userId, clientKey).map(this::view));
	}

	/** The plan as the database has it now, after the manager's work. */
	PlanView fresh(long userId, long planId) {
		return reading(() -> view(find(userId, planId)));
	}
}
