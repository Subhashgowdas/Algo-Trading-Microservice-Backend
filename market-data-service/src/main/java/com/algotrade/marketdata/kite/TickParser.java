package com.algotrade.marketdata.kite;

import java.math.BigDecimal;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.Tick.Depth;

/**
 * Kite ticker binary messages (kite.trade/docs/connect/v3/websocket). A message is a 2-byte packet
 * count, then each packet as a 2-byte length and its bytes; all big-endian. A 1-byte message is a
 * heartbeat. Packet length tells the mode:
 * <ul>
 *   <li>8: LTP (token, last price)</li>
 *   <li>28 / 32: an index in QUOTE / FULL (last, high, low, open, close, change; FULL adds the exchange time)</li>
 *   <li>44: QUOTE (last price, last quantity, average price, volume, buy and sell quantity, open, high, low, close)</li>
 *   <li>184: FULL (QUOTE, then last trade time, open interest and its day high and low, exchange time,
 *       and ten depth levels of 12 bytes: quantity, price, orders, 2 bytes padding; five bids then five asks)</li>
 * </ul>
 * Prices are in paise: divided by 100, but by 10,000,000 on CDS and 10,000 on BCD (the token's
 * last byte is its segment). A packet of another length is skipped.
 */
public final class TickParser {

	static final int SEGMENT_CDS = 3;
	static final int SEGMENT_BCD = 6;
	static final int SEGMENT_INDICES = 9;

	private TickParser() {}

	/** @return empty for a heartbeat or an unreadable message */
	public static List<Tick> parse(ByteBuffer message, Instant receivedAt) {
		ByteBuffer in = message.duplicate().order(ByteOrder.BIG_ENDIAN);
		if (in.remaining() < 2) {
			return List.of();
		}
		List<Tick> ticks = new ArrayList<>();
		try {
			int count = Short.toUnsignedInt(in.getShort());
			for (int i = 0; i < count && in.remaining() >= 2; i++) {
				int length = Short.toUnsignedInt(in.getShort());
				if (length > in.remaining()) {
					break;
				}
				ByteBuffer packet = in.slice(in.position(), length).order(ByteOrder.BIG_ENDIAN);
				in.position(in.position() + length);
				Tick tick = packet(packet, length, receivedAt);
				if (tick != null) {
					ticks.add(tick);
				}
			}
		} catch (BufferUnderflowException | IndexOutOfBoundsException e) {
			// a cut-off message: keep the packets read so far
		}
		return ticks;
	}

	private static Tick packet(ByteBuffer p, int length, Instant at) {
		if (length < 8) {
			return null;
		}
		long token = Integer.toUnsignedLong(p.getInt(0));
		int segment = (int) (token & 0xFF);
		int scale = segment == SEGMENT_CDS ? 7 : segment == SEGMENT_BCD ? 4 : 2;
		BigDecimal last = price(p, 4, scale);
		switch (length) {
			case 8:
				return new Tick(token, last, null, null, null, null, null, null, null, null, null, null, null, null,
						null, null, null, null, Mode.LTP, Tick.STREAM, at);
			case 28:
			case 32: {
				BigDecimal high = price(p, 8, scale);
				BigDecimal low = price(p, 12, scale);
				BigDecimal open = price(p, 16, scale);
				BigDecimal close = price(p, 20, scale);
				Instant exchange = length == 32 ? time(p, 28) : null;
				return new Tick(token, last, null, null, null, null, null, open, high, low, close, null, null, null, null,
						exchange, null, null, length == 32 ? Mode.FULL : Mode.QUOTE, Tick.STREAM, at);
			}
			case 44:
			case 184: {
				Long lastQty = unsigned(p, 8);
				BigDecimal average = price(p, 12, scale);
				Long volume = unsigned(p, 16);
				Long buyQty = unsigned(p, 20);
				Long sellQty = unsigned(p, 24);
				BigDecimal open = price(p, 28, scale);
				BigDecimal high = price(p, 32, scale);
				BigDecimal low = price(p, 36, scale);
				BigDecimal close = price(p, 40, scale);
				if (length == 44) {
					return new Tick(token, last, lastQty, average, volume, buyQty, sellQty, open, high, low, close, null,
							null, null, null, null, null, null, Mode.QUOTE, Tick.STREAM, at);
				}
				Instant lastTrade = time(p, 44);
				Long oi = unsigned(p, 48);
				Long oiHigh = unsigned(p, 52);
				Long oiLow = unsigned(p, 56);
				Instant exchange = time(p, 60);
				List<Depth> bids = new ArrayList<>(5);
				List<Depth> asks = new ArrayList<>(5);
				for (int level = 0; level < 10; level++) {
					int o = 64 + level * 12;
					Depth d = new Depth(price(p, o + 4, scale), Integer.toUnsignedLong(p.getInt(o)),
							Short.toUnsignedInt(p.getShort(o + 8)));
					(level < 5 ? bids : asks).add(d);
				}
				return new Tick(token, last, lastQty, average, volume, buyQty, sellQty, open, high, low, close, lastTrade,
						oi, oiHigh, oiLow, exchange, List.copyOf(bids), List.copyOf(asks), Mode.FULL, Tick.STREAM, at);
			}
			default:
				return null;
		}
	}

	private static BigDecimal price(ByteBuffer p, int offset, int scale) {
		return BigDecimal.valueOf(Integer.toUnsignedLong(p.getInt(offset)), scale);
	}

	private static Long unsigned(ByteBuffer p, int offset) {
		return Integer.toUnsignedLong(p.getInt(offset));
	}

	private static Instant time(ByteBuffer p, int offset) {
		long seconds = Integer.toUnsignedLong(p.getInt(offset));
		return seconds == 0 ? null : Instant.ofEpochSecond(seconds);
	}
}
