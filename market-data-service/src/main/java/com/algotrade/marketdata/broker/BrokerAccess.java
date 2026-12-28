package com.algotrade.marketdata.broker;

import java.util.Optional;
import java.util.function.Function;

import com.algotrade.marketdata.broker.MarketDataException.Reason;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessionException;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * The one way to a broker for a user: its data must be on, the user logged in to it today, and a session the
 * broker refuses is forgotten so the next call asks broker-service again.
 */
public class BrokerAccess {

	private final Broker broker;
	private final boolean enabled;
	private final BrokerSessions sessions;

	public BrokerAccess(Broker broker, boolean enabled, BrokerSessions sessions) {
		this.broker = broker;
		this.enabled = enabled;
		this.sessions = sessions;
	}

	public Broker broker() {
		return broker;
	}

	public boolean enabled() {
		return enabled;
	}

	/** Why nothing can be read while the broker's data is off. */
	public String offNote() {
		return broker.name() + " market data is turned off in market-data-service (" + broker.setting() + ").";
	}

	/** @throws MarketDataException OFF */
	public void requireOn() {
		if (!enabled) {
			throw new MarketDataException(Reason.OFF, offNote());
		}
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
				"Log in to " + broker.name() + " today to see its market data."));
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
}
