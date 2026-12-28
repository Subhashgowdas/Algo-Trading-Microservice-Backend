package com.algotrade.orderservice.broker.updates;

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

/** WebSocket frames as they arrive, and what becomes of them. */
class OrderSocketListenerTest {

	List<String> messages = new ArrayList<>();
	AtomicInteger alive = new AtomicInteger();
	List<String> closed = new ArrayList<>();
	WebSocket socket = mock(WebSocket.class);
	OrderSocketListener listener = new OrderSocketListener(messages::add, alive::incrementAndGet, closed::add);

	@Test
	void aMessageSplitOverFramesIsOne() {
		listener.onText(socket, "{\"a\":", false);
		listener.onText(socket, "1,", false);
		assertThat(messages).isEmpty();
		listener.onText(socket, "\"b\":2}", true);

		assertThat(messages).containsExactly("{\"a\":1,\"b\":2}");
		verify(socket, times(3)).request(1); // keeps asking for the next frame
	}

	@Test
	void aMessageTooLongIsDroppedWholeAndTheNextIsRead() {
		String part = "x".repeat(40_000);
		listener.onText(socket, part, false);
		listener.onText(socket, part, false);
		listener.onText(socket, "{\"tail\":1}", true);
		listener.onText(socket, "next", true);

		assertThat(messages).containsExactly("next");
	}

	@Test
	void heartbeatsKeepItAliveAndAreNotMessages() {
		listener.onBinary(socket, ByteBuffer.wrap(new byte[] { 0 }), true);
		listener.onPing(socket, ByteBuffer.allocate(0));

		assertThat(alive).hasValue(2);
		assertThat(messages).isEmpty();
	}

	@Test
	void aCloseOrAFailureIsReported() {
		listener.onClose(socket, 1006, "");
		listener.onError(socket, new java.io.IOException("reset"));

		assertThat(closed).containsExactly("closed by the broker (1006)", "failed: IOException");
	}
}
