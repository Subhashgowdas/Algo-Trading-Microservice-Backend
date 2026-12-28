package com.algotrade.marketdata.port;

import com.algotrade.security.brokersession.BrokerSession;

/** How a broker's live price socket is spoken to; the socket itself (opening, reopening) is the same for all. */
public interface TickerProtocol {

	/** The conversation on one new socket, with this user's login. */
	TickerChannel open(BrokerSession session);
}
