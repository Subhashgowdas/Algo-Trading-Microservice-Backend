package com.algotrade.marketdata.ticker;

import java.io.ByteArrayOutputStream;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.port.TickerChannel;
import com.algotrade.marketdata.port.TickerChannel.Message;

/** Puts one socket's messages together (they may come in pieces) and has the broker's {@link TickerChannel} read them. */
class TickerListener implements WebSocket.Listener {

	private static final Logger log = LoggerFactory.getLogger(TickerListener.class);
	/** 3000 instruments of Kite in FULL mode are about 560 KB; more than this is a fault. */
	private static final int MAX_BINARY = 1 << 20;
	private static final int MAX_TEXT = 64 * 1024;

	private final String of;
	private final TickerChannel channel;
	private final Consumer<Message> onMessage;
	private final Runnable onAlive;
	private final Consumer<String> onClosed;
	private final Clock clock;
	private final ByteArrayOutputStream binary = new ByteArrayOutputStream();
	private final StringBuilder text = new StringBuilder();
	private boolean tooLong;

	/** @param of whose socket, for the log */
	TickerListener(String of, TickerChannel channel, Consumer<Message> onMessage, Runnable onAlive, Consumer<String> onClosed,
			Clock clock) {
		this.of = of;
		this.channel = channel;
		this.onMessage = onMessage;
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
		if (binary.size() + data.remaining() > MAX_BINARY) {
			tooLong = true;
		} else if (!tooLong) {
			byte[] bytes = new byte[data.remaining()];
			data.get(bytes);
			binary.writeBytes(bytes);
		}
		if (last) {
			if (tooLong) {
				log.warn("{}: a message over {} bytes was dropped", of, MAX_BINARY);
			} else {
				hear(() -> channel.read(ByteBuffer.wrap(binary.toByteArray()), clock.instant()));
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
		if (text.length() + data.length() <= MAX_TEXT) {
			text.append(data);
		}
		if (last) {
			String whole = text.toString();
			text.setLength(0);
			hear(() -> channel.read(whole));
		}
		webSocket.request(1);
		return null;
	}

	@Override
	public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
		onAlive.run();
		return WebSocket.Listener.super.onPing(webSocket, message);
	}

	@Override
	public CompletionStage<?> onPong(WebSocket webSocket, ByteBuffer message) {
		onAlive.run();
		return WebSocket.Listener.super.onPong(webSocket, message);
	}

	@Override
	public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
		onClosed.accept("was closed by the broker (" + statusCode + (reason == null || reason.isBlank() ? "" : " " + reason) + ")");
		return null;
	}

	@Override
	public void onError(WebSocket webSocket, Throwable error) {
		onClosed.accept("failed: " + error.getClass().getSimpleName());
	}

	/** One message that cannot be read never stops the ones after it. */
	private void hear(java.util.function.Supplier<Message> read) {
		try {
			onMessage.accept(read.get());
		} catch (RuntimeException e) {
			log.warn("{}: a message could not be read", of, e);
		}
	}
}
