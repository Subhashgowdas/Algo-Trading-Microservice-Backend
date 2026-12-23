package com.algotrade.marketdata.ticks;

import java.nio.ByteBuffer;
import java.util.List;

/** Builds Kite ticker binary messages for tests (big-endian, prices in paise). */
public final class Packets {

	private Packets() {}

	/** One message of the given packets. */
	public static ByteBuffer message(List<byte[]> packets) {
		int size = 2 + packets.stream().mapToInt(p -> 2 + p.length).sum();
		ByteBuffer b = ByteBuffer.allocate(size);
		b.putShort((short) packets.size());
		for (byte[] p : packets) {
			b.putShort((short) p.length);
			b.put(p);
		}
		return b.flip();
	}

	public static byte[] ltp(long token, int paise) {
		return ByteBuffer.allocate(8).putInt((int) token).putInt(paise).array();
	}

	/** QUOTE (44 bytes). */
	public static byte[] quote(long token, int last, int lastQty, int avg, int volume, int buyQty, int sellQty, int open,
			int high, int low, int close) {
		return ByteBuffer.allocate(44).putInt((int) token).putInt(last).putInt(lastQty).putInt(avg).putInt(volume)
				.putInt(buyQty).putInt(sellQty).putInt(open).putInt(high).putInt(low).putInt(close).array();
	}

	/** FULL (184 bytes): QUOTE, times, open interest and depth (bid i: price last - i, ask i: last + 1 + i). */
	public static byte[] full(long token, int last, int volume, int close, long lastTrade, int oi, long exchangeTime) {
		ByteBuffer b = ByteBuffer.allocate(184);
		b.put(quote(token, last, 25, last, volume, 1000, 2000, close + 100, last + 500, close - 500, close));
		b.putInt((int) lastTrade).putInt(oi).putInt(oi + 10).putInt(oi - 10).putInt((int) exchangeTime);
		for (int i = 0; i < 5; i++) {
			b.putInt(100 + i).putInt(last - 5 - i).putShort((short) (3 + i)).putShort((short) 0);
		}
		for (int i = 0; i < 5; i++) {
			b.putInt(200 + i).putInt(last + 5 + i).putShort((short) (4 + i)).putShort((short) 0);
		}
		return b.array();
	}

	/** An index in QUOTE (28) or FULL (32). */
	public static byte[] index(long token, int last, int high, int low, int open, int close, Long exchangeTime) {
		ByteBuffer b = ByteBuffer.allocate(exchangeTime == null ? 28 : 32);
		b.putInt((int) token).putInt(last).putInt(high).putInt(low).putInt(open).putInt(close).putInt(last - close);
		if (exchangeTime != null) {
			b.putInt(exchangeTime.intValue());
		}
		return b.array();
	}
}
