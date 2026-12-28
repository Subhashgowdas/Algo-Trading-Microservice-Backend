package com.algotrade.marketdata.ticker;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/** A WebSocket that records what is sent and can deliver frames to its listener. */
public final class FakeSocket implements WebSocket {

	public final List<String> sent = new CopyOnWriteArrayList<>();
	/** Binary messages sent, and an empty one for each ping. */
	public final List<byte[]> bytes = new CopyOnWriteArrayList<>();
	final WebSocket.Listener listener;
	public volatile boolean closed;
	public volatile boolean aborted;

	public FakeSocket(WebSocket.Listener listener) {
		this.listener = listener;
	}

	/** The broker sends a binary message. */
	public void deliver(ByteBuffer message) {
		listener.onBinary(this, message, true);
	}

	/** The broker drops the connection. */
	public void drop() {
		closed = true;
		listener.onClose(this, 1006, "gone");
	}

	@Override
	public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
		sent.add(data.toString());
		return CompletableFuture.completedFuture(this);
	}

	@Override
	public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
		byte[] copy = new byte[data.remaining()];
		data.get(copy);
		bytes.add(copy);
		return CompletableFuture.completedFuture(this);
	}

	@Override
	public CompletableFuture<WebSocket> sendPing(ByteBuffer message) {
		bytes.add(new byte[0]);
		return CompletableFuture.completedFuture(this);
	}

	@Override
	public CompletableFuture<WebSocket> sendPong(ByteBuffer message) {
		return CompletableFuture.completedFuture(this);
	}

	@Override
	public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
		closed = true;
		return CompletableFuture.completedFuture(this);
	}

	@Override
	public void request(long n) {
	}

	@Override
	public String getSubprotocol() {
		return "";
	}

	@Override
	public boolean isOutputClosed() {
		return closed;
	}

	@Override
	public boolean isInputClosed() {
		return closed;
	}

	@Override
	public void abort() {
		aborted = true;
		closed = true;
	}
}
