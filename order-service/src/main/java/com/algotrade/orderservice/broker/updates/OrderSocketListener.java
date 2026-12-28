package com.algotrade.orderservice.broker.updates;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One user's WebSocket: puts split messages together, and tells of life and of the end. */
final class OrderSocketListener implements WebSocket.Listener {

	private static final Logger log = LoggerFactory.getLogger(OrderSocketListener.class);
	/** No order message is near this; a longer one is a fault, not an update. */
	private static final int MAX_MESSAGE = 64 * 1024;

	private final Consumer<String> onMessage;
	private final Runnable onAlive;
	private final Consumer<String> onClosed;
	private final StringBuilder message = new StringBuilder();
	private boolean tooLong;

	OrderSocketListener(Consumer<String> onMessage, Runnable onAlive, Consumer<String> onClosed) {
		this.onMessage = onMessage;
		this.onAlive = onAlive;
		this.onClosed = onClosed;
	}

	@Override
	public void onOpen(WebSocket webSocket) {
		onAlive.run();
		webSocket.request(1);
	}

	@Override
	public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
		onAlive.run();
		if (tooLong || message.length() + data.length() > MAX_MESSAGE) {
			tooLong = true;
		} else {
			message.append(data);
		}
		if (last) {
			String text = message.toString();
			boolean whole = !tooLong;
			message.setLength(0);
			tooLong = false;
			if (whole) {
				onMessage.accept(text);
			} else {
				log.warn("Order stream: a message over {} characters was dropped", MAX_MESSAGE);
			}
		}
		webSocket.request(1);
		return null;
	}

	@Override
	public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
		onAlive.run(); // a heartbeat
		webSocket.request(1);
		return null;
	}

	@Override
	public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer data) {
		onAlive.run();
		return WebSocket.Listener.super.onPing(webSocket, data);
	}

	@Override
	public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
		onClosed.accept("closed by the broker (" + statusCode + (reason == null || reason.isBlank() ? "" : " " + reason) + ")");
		return null;
	}

	@Override
	public void onError(WebSocket webSocket, Throwable error) {
		onClosed.accept("failed: " + error.getClass().getSimpleName());
	}
}
