package com.algotrade.orderservice.broker;

/** What happens to an order above the exchange's freeze quantity at a broker. */
public enum FreezeHandling {
	/** AlgoTrade refuses it before anything is sent. */
	REFUSE,
	/** The broker splits it into orders within the limit (an "autoslice" order). */
	AUTOSLICE
}
