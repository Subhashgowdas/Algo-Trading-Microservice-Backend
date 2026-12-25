package com.algotrade.marketdata.port;

/** A user's live tick connection to the broker. */
public interface TickStream {

	boolean isConnected(long userId);

	/** Instruments streamed for the user now. */
	int subscribed(long userId);
}
