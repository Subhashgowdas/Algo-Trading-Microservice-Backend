package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

/**
 * A plan's prices, or the new ones asked for it (null: unchanged, or a price its entry does not have).
 *
 * @param entry   the entry's limit
 * @param trigger the trigger of a stop-loss entry
 */
public record PlanPrices(BigDecimal entry, BigDecimal trigger, BigDecimal stop, BigDecimal target) {

	public static final PlanPrices NONE = new PlanPrices(null, null, null, null);

	/** New stop and target only (null: unchanged). */
	public static PlanPrices exits(BigDecimal stop, BigDecimal target) {
		return new PlanPrices(null, null, stop, target);
	}

	/** Only the prices that differ from {@code now}. */
	public PlanPrices changesTo(PlanPrices now) {
		return new PlanPrices(changed(entry, now.entry), changed(trigger, now.trigger), changed(stop, now.stop),
				changed(target, now.target));
	}

	/** The prices after this change of {@code now}. */
	public PlanPrices over(PlanPrices now) {
		return new PlanPrices(entry != null ? entry : now.entry, trigger != null ? trigger : now.trigger,
				stop != null ? stop : now.stop, target != null ? target : now.target);
	}

	/** Changes the waiting entry order itself, not only what follows its fill. */
	public boolean movesEntry() {
		return entry != null || trigger != null;
	}

	public boolean isEmpty() {
		return !movesEntry() && stop == null && target == null;
	}

	private static BigDecimal changed(BigDecimal asked, BigDecimal now) {
		return asked == null || (now != null && asked.compareTo(now) == 0) ? null : asked;
	}
}
