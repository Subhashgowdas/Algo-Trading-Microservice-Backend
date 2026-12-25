package com.algotrade.marketdata.ticker;

import java.io.ByteArrayOutputStream;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.kite.KiteHttp;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickParser;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One user's Kite ticker socket. Binary messages are ticks (or a 1-byte heartbeat) and may come in
 * pieces; text messages are JSON: errors and notices are logged, order updates ignored (order-service
 * has its own socket for those).
 */
class TickerListener implements WebSocket.Listener {

	private static final Logger log = LoggerFactory.getLogger(TickerListener.class);
	/** 3000 instruments in FULL mode is about 560 KB; more is a fault. */
	private static final int MAX_MESSAGE = 1 << 20;

	private final long userId;
	private final Consumer<List<Tick>> onTicks;
	private final Runnable onAlive;
	private final Consumer<String> onClosed;
	private final Clock clock;
	private final JsonMapper json = JsonMapper.builder().build();
	private final ByteArrayOutputStream binary = new ByteArrayOutputStream();
	private final StringBuilder text = new StringBuilder();
	private boolean tooLong;

	TickerListener(long userId, Consumer<List<Tick>> onTicks, Runnable onAlive, Consumer<String> onClosed, Clock clock) {
		this.userId = userId;
		this.onTicks = onTicks;
		this.onAlive = onAlive;
		this.onClosed = onClosed;
		this.clock = clock;
	}

	@Override
	public void onOpen(WebSocket webSocket) {
		onAlive.run();
		webSocket.request(1);
	}

	@Override
	public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
		onAlive.run();
		if (binary.size() + data.remaining() > MAX_MESSAGE) {
			tooLong = true;
		} else if (!tooLong) {
			byte[] bytes = new byte[data.remaining()];
			data.get(bytes);
			binary.writeBytes(bytes);
		}
		if (last) {
			if (tooLong) {
				log.warn("Kite ticker for user {}: a message over {} bytes was dropped", userId, MAX_MESSAGE);
			} else if (binary.size() > 1) {
				List<Tick> ticks = TickParser.parse(ByteBuffer.wrap(binary.toByteArray()), clock.instant());
				if (!ticks.isEmpty()) {
					onTicks.accept(ticks);
				}
			}
			binary.reset();
			tooLong = false;
		}
		webSocket.request(1);
		return null;
	}

	@Override
	public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
		onAlive.run();
		if (text.length() + data.length() <= 64 * 1024) {
			text.append(data);
		}
		if (last) {
			handle(text.toString());
			text.setLength(0);
		}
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

	private void handle(String message) {
		JsonNode root;
		try {
			root = json.readTree(message);
		} catch (JacksonException e) {
			return;
		}
		String type = KiteHttp.text(root.path("type"));
		if ("error".equals(type) || "message".equals(type)) {
			log.warn("Kite ticker for user {} says: {}", userId, KiteHttp.text(root.path("data")));
		}
	}
}
