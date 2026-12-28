package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

/**
 * What the option rules need to know about the trader's options at the plan's broker.
 *
 * @param premiumToday premium paid today for options bought, entries still waiting included
 * @param cover        units of options already bought that cap the loss when the plan's option is sold (same
 *                     underlying, call or put alike, expiring no earlier), less the units options already sold
 *                     use up; null when the plan is not on an option
 */
public record OptionUse(BigDecimal premiumToday, BigDecimal cover) {

	/** No option bought today, and a plan that is not on an option. */
	public static final OptionUse NONE = new OptionUse(BigDecimal.ZERO, null);

	/** Whether the plan is on an option. */
	boolean onOption() {
		return cover != null;
	}
}
