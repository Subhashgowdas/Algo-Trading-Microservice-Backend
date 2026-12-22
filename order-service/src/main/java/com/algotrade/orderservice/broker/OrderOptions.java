package com.algotrade.orderservice.broker;

/**
 * The choices of an order beyond side, type, quantity and prices. Which values a broker accepts is
 * in its {@link BrokerCapabilities}; the broker's own rules are checked by its adapter.
 *
 * @param validityMinutes   TTL only: how many minutes the order lives
 * @param disclosedQuantity equity only: how much of the quantity the market sees; null: all
 * @param icebergLegs       ICEBERG only: how many legs the order is shown in
 * @param auctionNumber     AUCTION only: the exchange's auction number
 */
public record OrderOptions(Variety variety, Product product, Validity validity, Integer validityMinutes,
		Integer disclosedQuantity, Integer icebergLegs, String auctionNumber) {

	public OrderOptions {
		if (variety == null || product == null || validity == null) {
			throw new IllegalArgumentException("An order needs a variety, a product and a validity");
		}
	}

	/** A regular order in {@code product}, valid for the day: what stops, targets and exits use. */
	public static OrderOptions regular(Product product) {
		return new OrderOptions(Variety.REGULAR, product, Validity.DAY, null, null, null, null);
	}
}
