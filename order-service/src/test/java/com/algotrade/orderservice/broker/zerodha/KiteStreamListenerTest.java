package com.algotrade.orderservice.broker.zerodha;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/** Kite's WebSocket messages, as the listener receives them. */
class KiteStreamListenerTest {

	List<JsonNode> orders = new ArrayList<>();
	AtomicInteger alive = new AtomicInteger();
	List<String> closed = new ArrayList<>();
	WebSocket socket = mock(WebSocket.class);
	KiteStreamListener listener = new KiteStreamListener(7, orders::add, alive::incrementAndGet, closed::add);

	static final String ORDER = "{\"type\":\"order\",\"id\":\"\",\"data\":{\"order_id\":\"100\",\"status\":\"COMPLETE\","
			+ "\"tag\":\"ATFILLED00001\",\"average_price\":1450.5,\"filled_quantity\":10,\"quantity\":10}}";

	@Test
	void anOrderMessageSplitOverFramesIsOneUpdate() {
		listener.onText(socket, ORDER.substring(0, 40), false);
		listener.onText(socket, ORDER.substring(40, 90), false);
		assertThat(orders).isEmpty();
		listener.onText(socket, ORDER.substring(90), true);

		assertThat(orders).hasSize(1);
		assertThat(ZerodhaBroker.report(orders.getFirst()).tag()).isEqualTo("ATFILLED00001");
		verify(socket, times(3)).request(1); // keeps asking for the next frame
	}

	@Test
	void heartbeatsKeepItAliveAndAreNotUpdates() {
		listener.onBinary(socket, ByteBuffer.wrap(new byte[] { 0 }), true);
		listener.onBinary(socket, ByteBuffer.wrap(new byte[] { 0 }), true);

		assertThat(alive).hasValue(2);
		assertThat(orders).isEmpty();
	}

	@Test
	void errorsAndOtherMessagesAreNotUpdates() {
		listener.onText(socket, "{\"type\":\"error\",\"data\":\"Invalid access token\"}", true);
		listener.onText(socket, "{\"type\":\"message\",\"data\":\"hello\"}", true);
		listener.onText(socket, "not json", true);
		listener.onText(socket, "{\"type\":\"order\",\"data\":\"not an order\"}", true);

		assertThat(orders).isEmpty();
	}

	@Test
	void aCloseOrAFailureIsReported() {
		listener.onClose(socket, 1006, "");
		listener.onError(socket, new java.io.IOException("reset"));

		assertThat(closed).containsExactly("closed by Kite (1006)", "failed: IOException");
	}
}
