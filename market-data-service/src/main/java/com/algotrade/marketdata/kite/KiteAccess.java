package com.algotrade.marketdata.kite;

import java.util.Optional;
import java.util.function.Function;

import com.algotrade.marketdata.kite.MarketDataException.Reason;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessionException;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * The one way to Kite for a user: data must be on, the user logged in to Zerodha today, and a
 * session Kite refuses is forgotten so the next call asks broker-service again.
 */
public class KiteAccess {

	public static final String BROKER = "ZERODHA";

	private final boolean enabled;
	private final BrokerSessions sessions;

	public KiteAccess(boolean enabled, BrokerSessions sessions) {
		this.enabled = enabled;
		this.sessions = sessions;
	}

	public boolean enabled() {
		return enabled;
	}

	/**
	 * The user's session, or empty without a login today.
	 *
	 * @throws MarketDataException OFF, or UNAVAILABLE when broker-service cannot be asked
	 */
	public Optional<BrokerSession> find(long userId) {
		requireOn();
		try {
			return sessions.find(userId);
		} catch (BrokerSessionException e) {
			throw new MarketDataException(Reason.UNAVAILABLE, e.getMessage());
		}
	}

	/** @throws MarketDataException OFF, NOT_LOGGED_IN or UNAVAILABLE */
	public BrokerSession session(long userId) {
		return find(userId).orElseThrow(() -> new MarketDataException(Reason.NOT_LOGGED_IN,
				"Log in to Zerodha today to see its market data."));
	}

	/** Runs {@code call} with the user's session; a refused session is forgotten. */
	public <T> T with(long userId, Function<BrokerSession, T> call) {
		BrokerSession session = session(userId);
		try {
			return call.apply(session);
		} catch (MarketDataException e) {
			if (e.reason() == Reason.NOT_LOGGED_IN) {
				sessions.forget(userId);
			}
			throw e;
		}
	}

	public void forget(long userId) {
		sessions.forget(userId);
	}

	private void requireOn() {
		if (!enabled) {
			throw new MarketDataException(Reason.OFF,
					"Zerodha market data is turned off in market-data-service (app.kite.enabled).");
		}
	}
}
