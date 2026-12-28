package com.algotrade.marketdata.fyers;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Messages as Fyers's price socket sends them. */
final class FyersPackets {

	private FyersPackets() {}

	/** The answer to a login. */
	static ByteBuffer login(boolean taken, int acknowledgeEvery) {
		return ByteBuffer.allocate(15).putShort((short) 13).put((byte) 1).put((byte) 2).put((byte) 1).putShort((short) 1)
				.put((byte) (taken ? 'K' : 'N')).put((byte) 2).putShort((short) 4).putInt(acknowledgeEvery).flip();
	}

	static ByteBuffer prices(int number, List<byte[]> records) {
		ByteBuffer out = ByteBuffer.allocate(9 + records.stream().mapToInt(r -> r.length).sum());
		out.putShort((short) 0).put((byte) 6).putInt(number).putShort((short) records.size());
		records.forEach(out::put);
		return out.flip();
	}

	static byte[] snapshot(int id, String topic, int multiplier, int precision, int... values) {
		byte[] name = topic.getBytes(StandardCharsets.UTF_8);
		return ByteBuffer.allocate(4 + name.length + 1 + 4 * values.length + 5 + 3).put((byte) 83).putShort((short) id)
				.put((byte) name.length).put(name).put(values(values)).putShort((short) 0).putShort((short) multiplier)
				.put((byte) precision).put(new byte[3]).array();
	}

	static byte[] update(int id, int... values) {
		return ByteBuffer.allocate(4 + 4 * values.length).put((byte) 85).putShort((short) id).put(values(values)).array();
	}

	private static byte[] values(int... values) {
		ByteBuffer out = ByteBuffer.allocate(1 + 4 * values.length).put((byte) values.length);
		for (int v : values) {
			out.putInt(v);
		}
		return out.array();
	}
}
