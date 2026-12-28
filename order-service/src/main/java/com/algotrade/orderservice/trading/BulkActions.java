package com.algotrade.orderservice.trading;

import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.TradingDtos.BulkResult;

/**
 * One request for many plans: square off every position, or cancel every waiting entry, at one broker. Each
 * plan goes as if asked for on its own, so one that is refused does not hold up the rest and says why.
 */
@Service
public class BulkActions {

	private static final Logger log = LoggerFactory.getLogger(BulkActions.class);

	private final BrokerSides sides;
	private final PlanViews views;
	private final PlanService plans;
	private final OrderManager manager;
	private final TradePlanRepository repository;

	BulkActions(BrokerSides sides, PlanViews views, PlanService plans, OrderManager manager,
			TradePlanRepository repository) {
		this.sides = sides;
		this.views = views;
		this.plans = plans;
		this.manager = manager;
		this.repository = repository;
	}

	/**
	 * Closes every open position at market; those already being closed are left alone. Positions sold go first:
	 * buying them back frees margin, while closing a bought option first would leave a sold one without its cover.
	 */
	public List<BulkResult> exitAll(long userId, String brokerCode) {
		List<TradePlan> open = at(userId, brokerCode, PlanStatus.OPEN).stream().filter(p -> !p.isExitRequested())
				.sorted(Comparator.comparing((TradePlan p) -> p.getSide() == Side.LONG)).toList();
		return each(userId, open, plan -> plans.exit(userId, plan.getId()));
	}

	/** Cancels every entry still waiting. The stops and targets of open positions stay. */
	public List<BulkResult> cancelAll(long userId, String brokerCode) {
		return each(userId, at(userId, brokerCode, PlanStatus.PENDING_ENTRY), plan -> plans.cancel(userId, plan.getId()));
	}

	private List<TradePlan> at(long userId, String brokerCode, PlanStatus status) {
		String code = sides.brokerFor(brokerCode);
		return views.reading(() -> repository.findByUserIdAndStatus(userId, status)).stream()
				.filter(p -> code.equals(p.getBrokerCode())).sorted(Comparator.comparing(TradePlan::getId)).toList();
	}

	/** @param action for a plan of its own; a leg closes its whole strategy, in its own order */
	private List<BulkResult> each(long userId, List<TradePlan> found, Consumer<TradePlan> action) {
		return found.stream().map(plan -> {
			try {
				if (plan.isLeg()) {
					manager.exitStrategy(userId, plan.getStrategyId());
				} else {
					action.accept(plan);
				}
				return new BulkResult(plan.getId(), plan.getInstrument(), true, null, null);
			} catch (TradingException e) {
				return new BulkResult(plan.getId(), plan.getInstrument(), false, e.getCode(), e.getMessage());
			} catch (RuntimeException e) {
				log.error("Plan {} failed in a request for many", plan.getId(), e);
				return new BulkResult(plan.getId(), plan.getInstrument(), false, "ERROR", "Something went wrong; try it on its own.");
			}
		}).toList();
	}
}
