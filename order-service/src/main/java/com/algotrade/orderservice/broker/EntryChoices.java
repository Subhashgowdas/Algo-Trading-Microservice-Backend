package com.algotrade.orderservice.broker;

/**
 * What a plan asks for its orders, beyond prices: the product of all its orders, and how its
 * entry is placed. Any value may be null in a request: the broker's default then applies (see
 * {@code TradingService}, which resolves them before the plan is decided).
 *
 * @param variety         the entry's variety: REGULAR, AMO or ICEBERG
 * @param validity        the entry's validity
 * @param validityMinutes TTL only
 * @param icebergLegs     ICEBERG only
 */
public record EntryChoices(Product product, Variety variety, Validity validity, Integer validityMinutes,
		Integer icebergLegs) {

	/** Nothing asked: the broker's defaults (a regular entry valid for the day, its default product). */
	public static final EntryChoices NONE = new EntryChoices(null, null, null, null, null);

	/** The entry order's options; nulls become a regular DAY order in {@code fallback}. */
	public OrderOptions entryOptions(Product fallback) {
		return new OrderOptions(variety == null ? Variety.REGULAR : variety, product == null ? fallback : product,
				validity == null ? Validity.DAY : validity, validityMinutes, null, icebergLegs, null);
	}
}
