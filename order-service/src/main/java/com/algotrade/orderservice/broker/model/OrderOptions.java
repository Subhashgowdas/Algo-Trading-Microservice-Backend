package com.algotrade.orderservice.broker.model;

/**
 * The choices of an order beyond side, type, quantity and prices. Which values a broker accepts is
 * in its {@link com.algotrade.orderservice.broker.BrokerProfile}; its own rules are its
 * {@link com.algotrade.orderservice.broker.port.BrokerRules}.
 *
 * @param validityMinutes   TTL only: how many minutes the order lives
 * @param disclosedQuantity equity only: how much of the quantity the market sees; null: all
 * @param icebergLegs       ICEBERG only: how many legs the order is shown in
 */
public record OrderOptions(Variety variety, Product product, Validity validity, Integer validityMinutes,
		Integer disclosedQuantity, Integer icebergLegs) {

	public OrderOptions {
		if (variety == null || product == null || validity == null) {
			throw new IllegalArgumentException("An order needs a variety, a product and a validity");
		}
	}

	/** A regular order in {@code product}, valid for the day: what stops, targets and exits use. */
	public static OrderOptions regular(Product product) {
		return new OrderOptions(Variety.REGULAR, product, Validity.DAY, null, null, null);
	}
}
