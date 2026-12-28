package com.algotrade.marketdata.port;

import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;

/** The conversation on one live price socket: what to send, and what the messages that come in mean. */
public interface TickerChannel {

	/** Something to send. */
	sealed interface Frame {
		record Text(String text) implements Frame {}

		record Binary(byte[] bytes) implements Frame {}

		/** A WebSocket ping: the answer shows the connection is alive while no price moves. */
		record Ping() implements Frame {}
	}

	/**
	 * What came in.
	 *
	 * @param replies to send back
	 * @param notice  something the broker says, for the log; null: nothing
	 * @param refused the broker does not take this login: close, and ask for the session again
	 */
	record Message(List<Tick> ticks, List<Frame> replies, String notice, boolean refused) {

		public static final Message NOTHING = new Message(List.of(), List.of(), null, false);

		public static Message ticks(List<Tick> ticks) {
			return ticks.isEmpty() ? NOTHING : new Message(ticks, List.of(), null, false);
		}

		public static Message notice(String notice) {
			return new Message(List.of(), List.of(), notice, false);
		}
	}

	/** Where to connect. May carry the login: never logged. */
	URI uri();

	/** Sent with the request to connect, for a broker that wants the login there: never logged. */
	default Map<String, String> headers() {
		return Map.of();
	}

	/** Sent as soon as the socket is open. */
	default List<Frame> opening() {
		return List.of();
	}

	/** Whether instruments may be subscribed now (a broker may first have to accept the login). */
	default boolean ready() {
		return true;
	}

	/** What the socket takes; each instrument counts {@link #cost}. */
	int capacity();

	default int cost(Mode mode) {
		return 1;
	}

	/** The messages that bring what is subscribed from {@code before} to {@code after} (instrument tokens). */
	List<Frame> change(Map<Long, Mode> before, Map<Long, Mode> after);

	/** Asked every second: what keeps the connection open, when it is due. */
	default List<Frame> heartbeat(Instant now) {
		return List.of();
	}

	/** A socket that sent nothing at all for this long is reopened. */
	Duration silentFor();

	Message read(ByteBuffer binary, Instant receivedAt);

	Message read(String text);
}
