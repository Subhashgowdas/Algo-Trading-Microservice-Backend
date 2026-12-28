package com.algotrade.orderservice.broker.port;

import java.util.List;

/**
 * Whose charges, contract sizes and margins a trader's account at a broker goes by: a live broker's its own; a
 * simulated one's those of the live broker the trader is logged in to, so what a screen names is always the
 * broker the trader knows.
 */
@FunctionalInterface
public interface BrokerMarket {

	/** Broker codes, the one that applies to {@code userId} first; empty: a simulated broker with no feed. */
	List<String> codes(long userId);
}
