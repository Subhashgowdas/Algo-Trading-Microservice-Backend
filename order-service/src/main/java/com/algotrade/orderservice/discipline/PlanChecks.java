package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.plain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** {@link Layer#PLAN}: the plan is worth taking, with enough reward for its risk. */
final class PlanChecks {

	private PlanChecks() {}

	/**
	 * The reward (target from {@code basis}) against the risk ({@code perUnit}, stop from {@code basis}).
	 *
	 * @param perUnit above zero
	 */
	static Check rewardToRisk(BigDecimal target, BigDecimal basis, BigDecimal perUnit, TradingRules rules) {
		BigDecimal rewardToRisk = target.subtract(basis).abs().divide(perUnit, 2, RoundingMode.HALF_UP);
		return rewardToRisk.compareTo(rules.minRewardToRisk()) >= 0
				? Check.pass(CheckCode.REWARD_TO_RISK, "Reward is " + rewardToRisk + "× the risk.")
				: Check.fail(CheckCode.REWARD_TO_RISK, "Reward is only " + rewardToRisk + "× the risk; at least "
						+ plain(rules.minRewardToRisk()) + "× is required.");
	}
}
