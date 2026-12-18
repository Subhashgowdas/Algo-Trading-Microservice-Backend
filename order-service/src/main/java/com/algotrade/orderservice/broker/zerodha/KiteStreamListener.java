package com.algotrade.orderservice.broker.zerodha;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One user's Kite WebSocket. Kite sends order updates as text messages
 * {@code {"type":"order","data":{...}}} (the same order shape as the order book), errors as
 * {@code {"type":"error","data":"..."}}, and a one-byte binary heartbeat about every second.
 * Market ticks are binary too, but nothing is subscribed, so none come.
 */
class KiteStreamListener implements WebSocket.Listener {

	private static final Logger log = LoggerFactory.getLogger(KiteStreamListener.class);
	/** No order message is near this; a longer one is a fault, not an update. */
	private static final int MAX_MESSAGE = 64 * 1024;

	private final long userId;
	private final Consumer<JsonNode> onOrder;
	private final Runnable onAlive;
	private final Consumer<String> onClosed;
	private final JsonMapper json = JsonMapper.builder().build();
	private final StringBuilder message = new StringBuilder();

	KiteStreamListener(long userId, Consumer<JsonNode> onOrder, Runnable onAlive, Consumer<String> onClosed) {
		this.userId = userId;
		this.onOrder = onOrder;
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
		if (message.length() + data.length() > MAX_MESSAGE) {
			log.warn("Kite stream for user {}: message over {} characters dropped", userId, MAX_MESSAGE);
			message.setLength(0);
		} else {
			message.append(data);
		}
		if (last) {
			String text = message.toString();
			message.setLength(0);
			handle(text);
		}
		webSocket.request(1);
		return null;
	}

	@Override
	public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
		onAlive.run(); // heartbeat
		webSocket.request(1);
		return null;
	}

	@Override
	public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
		onAlive.run();
		webSocket.request(1);
		return WebSocket.Listener.super.onPing(webSocket, message);
	}

	@Override
	public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
		onClosed.accept("closed by Kite (" + statusCode + (reason == null || reason.isBlank() ? "" : " " + reason) + ")");
		return null;
	}

	@Override
	public void onError(WebSocket webSocket, Throwable error) {
		onClosed.accept("failed: " + error.getClass().getSimpleName());
	}

	private void handle(String text) {
		JsonNode root;
		try {
			root = json.readTree(text);
		} catch (JacksonException e) {
			log.warn("Kite stream for user {}: unreadable message ignored", userId);
			return;
		}
		String type = KiteClient.text(root.path("type"));
		if ("order".equals(type) && root.path("data").isObject()) {
			onOrder.accept(root.path("data"));
		} else if ("error".equals(type)) {
			log.warn("Kite stream for user {} reports: {}", userId, KiteClient.text(root.path("data")));
		}
	}
}
