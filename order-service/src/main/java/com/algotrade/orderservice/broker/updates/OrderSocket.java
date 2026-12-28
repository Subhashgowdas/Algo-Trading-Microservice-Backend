package com.algotrade.orderservice.broker.updates;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.security.brokersession.BrokerSession;

/** One broker's WebSocket for order updates: where it is, what is said on it and how its messages read. */
public interface OrderSocket {

	/**
	 * Where to connect and the headers sent with it. Never logged: either may carry the token.
	 */
	record Address(URI uri, Map<String, String> headers) {}

	Address address(BrokerSession session);

	/** Sent once, right after connecting; null: nothing. */
	default String hello() {
		return null;
	}

	/** Sent every {@link #pingEvery}; null: the broker keeps the line alive itself. */
	default String ping() {
		return null;
	}

	default Duration pingEvery() {
		return Duration.ofSeconds(10);
	}

	/** A line that says nothing for this long is taken as dead and opened again. */
	Duration silentFor();

	/**
	 * The order updates in one whole message; none for anything else.
	 *
	 * @throws RuntimeException when the message cannot be read
	 */
	List<BrokerOrderReport> read(String message);
}
