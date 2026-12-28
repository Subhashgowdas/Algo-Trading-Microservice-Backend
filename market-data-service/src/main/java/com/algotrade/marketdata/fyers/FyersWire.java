package com.algotrade.marketdata.fyers;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The bytes of Fyers's price socket, as Fyers's own client writes and reads them. A message is its length, a type and
 * its fields, big-endian; prices come as {@link Record}s of numbers whose places have a meaning (see
 * {@link FyersTopic}).
 */
final class FyersWire {

	/** What a message is. */
	static final int LOGIN = 1;
	static final int ACKNOWLEDGE = 3;
	static final int SUBSCRIBE = 4;
	static final int UNSUBSCRIBE = 5;
	static final int PRICES = 6;
	static final int MODE = 12;
	static final int NOTICE = 51;

	/** What a price record is. */
	static final int SNAPSHOT = 83;
	static final int UPDATE = 85;
	static final int LIGHT = 76;

	/** In a price record: the value did not change, or there is none. */
	static final int ABSENT = Integer.MIN_VALUE;

	private static final byte[] HEARTBEAT = { 0, 1, 11 };
	private static final int CHANNEL = 11;
	private static final char FULL = 'F';
	private static final String DONE = "K";
	private static final byte[] PRODUCTION = { 'P' };
	/** What Fyers's own client adds to the length of a subscription. */
	private static final int SUBSCRIPTION_OVERHEAD = 18;

	private FyersWire() {}

	/**
	 * One instrument's (topic's) numbers.
	 *
	 * @param name       the topic (sf|nse_cm|3045); null in an update: the snapshot named it
	 * @param multiplier with {@code precision}, only in a snapshot: price = value / (10^precision × multiplier)
	 */
	record Record(int kind, int id, String name, int[] values, int multiplier, int precision) {}

	/** @param number of the message, for the acknowledgement */
	record Prices(long number, List<Record> records) {}

	/** Whether Fyers took what was asked. @param acknowledgeEvery after a login: so many price messages */
	record Reply(boolean done, long acknowledgeEvery) {}

	record Notice(int code, String text) {}

	// ---------------------------------------------------------------- out

	/** @param token {@code appId:accessToken} */
	static byte[] login(String token, String source) {
		byte[] key = token.getBytes(StandardCharsets.UTF_8);
		byte[] name = source.getBytes(StandardCharsets.UTF_8);
		int size = 4 + 4 * 3 + key.length + PRODUCTION.length + 1 + name.length;
		ByteBuffer out = message(size, size - 2, LOGIN, 4);
		field(out, 1, key);
		field(out, 2, PRODUCTION);
		field(out, 3, new byte[] { 1 });
		field(out, 4, name);
		return out.array();
	}

	/** Every field of every price, not the last price alone. */
	static byte[] fullPrices() {
		ByteBuffer out = message(4 + 3 + Long.BYTES + 3 + 1, 0, MODE, 2);
		field(out, 1, ByteBuffer.allocate(Long.BYTES).putLong(1L << CHANNEL).array());
		field(out, 2, new byte[] { FULL });
		return out.array();
	}

	/** @param type SUBSCRIBE or UNSUBSCRIBE. @param tokenLength of the login's token: the client counts it in */
	static byte[] topics(int type, Collection<String> topics, int tokenLength, String source) {
		int size = Short.BYTES + topics.stream().mapToInt(t -> 1 + t.length()).sum();
		ByteBuffer list = ByteBuffer.allocate(size).putShort((short) topics.size());
		topics.forEach(t -> list.put((byte) t.length()).put(t.getBytes(StandardCharsets.US_ASCII)));
		ByteBuffer out = message(4 + 3 + size + 3 + 1, SUBSCRIPTION_OVERHEAD + size + tokenLength + source.length(), type, 2);
		field(out, 1, list.array());
		field(out, 2, new byte[] { CHANNEL });
		return out.array();
	}

	static byte[] acknowledge(long number) {
		int size = 4 + 3 + Integer.BYTES;
		ByteBuffer out = message(size, size - 2, ACKNOWLEDGE, 1);
		field(out, 1, ByteBuffer.allocate(Integer.BYTES).putInt((int) number).array());
		return out.array();
	}

	static byte[] heartbeat() {
		return HEARTBEAT.clone();
	}

	private static ByteBuffer message(int size, int length, int type, int fields) {
		return ByteBuffer.allocate(size).putShort((short) length).put((byte) type).put((byte) fields);
	}

	private static void field(ByteBuffer out, int id, byte[] value) {
		out.put((byte) id).putShort((short) value.length).put(value);
	}

	// ---------------------------------------------------------------- in

	/** The type of a message; 0 for one too short to have any. */
	static int type(ByteBuffer in) {
		return in.remaining() < 3 ? 0 : unsigned(in.get(in.position() + 2));
	}

	/** The answer to a login, a subscription or an unsubscription. */
	static Reply reply(ByteBuffer message) {
		boolean done = false;
		long every = 0;
		ByteBuffer in = message.slice().position(3);
		int fields = unsigned(in.get());
		for (int i = 0; i < fields && in.remaining() >= 3; i++) {
			int id = unsigned(in.get());
			byte[] value = bytes(in, Short.toUnsignedInt(in.getShort()));
			if (i == 0) {
				done = DONE.equals(new String(value, StandardCharsets.UTF_8));
			} else if (id == 2 && value.length == Integer.BYTES) {
				every = Integer.toUnsignedLong(ByteBuffer.wrap(value).getInt());
			}
		}
		return new Reply(done, every);
	}

	static Notice notice(ByteBuffer message) {
		int code = 0;
		String text = "";
		ByteBuffer in = message.slice().position(3);
		int fields = unsigned(in.get());
		for (int i = 0; i < fields && in.remaining() >= 3; i++) {
			int id = unsigned(in.get());
			byte[] value = bytes(in, Short.toUnsignedInt(in.getShort()));
			if (id == 1 && value.length == Integer.BYTES) {
				code = ByteBuffer.wrap(value).getInt();
			} else if (id == 2) {
				text = new String(value, StandardCharsets.UTF_8);
			}
		}
		return new Notice(code, text);
	}

	/** Reads as far as the message is whole: a cut-off record ends it, the ones before it count. */
	static Prices prices(ByteBuffer message) {
		ByteBuffer in = message.slice().position(3);
		long number = Integer.toUnsignedLong(in.getInt());
		int count = Short.toUnsignedInt(in.getShort());
		List<Record> records = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			Optional<Record> next = record(in);
			if (next.isEmpty()) {
				break;
			}
			records.add(next.get());
		}
		return new Prices(number, records);
	}

	private static Optional<Record> record(ByteBuffer in) {
		try {
			int kind = unsigned(in.get());
			int id = Short.toUnsignedInt(in.getShort());
			return switch (kind) {
				case SNAPSHOT -> {
					String name = text(in);
					int[] values = values(in, unsigned(in.get()));
					in.getShort();
					int multiplier = Short.toUnsignedInt(in.getShort());
					int precision = unsigned(in.get());
					text(in); // exchange, its token and the symbol: we know them from the topic
					text(in);
					text(in);
					yield Optional.of(new Record(kind, id, name, values, multiplier, precision));
				}
				case UPDATE -> Optional.of(new Record(kind, id, null, values(in, unsigned(in.get())), 0, 0));
				case LIGHT -> Optional.of(new Record(kind, id, null, values(in, 1), 0, 0));
				default -> Optional.empty(); // its length is not known, nor where the next one starts
			};
		} catch (BufferUnderflowException e) {
			return Optional.empty();
		}
	}

	private static int[] values(ByteBuffer in, int count) {
		int[] values = new int[count];
		for (int i = 0; i < count; i++) {
			values[i] = in.getInt();
		}
		return values;
	}

	private static String text(ByteBuffer in) {
		return new String(bytes(in, unsigned(in.get())), StandardCharsets.UTF_8);
	}

	private static byte[] bytes(ByteBuffer in, int length) {
		byte[] bytes = new byte[Math.min(length, in.remaining())];
		in.get(bytes);
		return bytes;
	}

	private static int unsigned(byte b) {
		return Byte.toUnsignedInt(b);
	}
}
