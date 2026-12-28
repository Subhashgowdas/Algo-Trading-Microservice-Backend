package com.algotrade.marketdata.fyers;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Reads one Protocol Buffers message field by field: {@code while (in.next()) switch (in.field()) ...}. A field that is
 * not asked for is passed over. Only what Fyers's order book messages use: numbers, texts and messages inside messages.
 */
final class ProtoFields {

	private static final int VARINT = 0;
	private static final int FIXED_64 = 1;
	private static final int BYTES = 2;
	private static final int FIXED_32 = 5;

	private final ByteBuffer in;
	private int field;
	private long number;
	private ByteBuffer bytes;

	ProtoFields(ByteBuffer in) {
		this.in = in;
	}

	/** @throws IllegalArgumentException or a buffer exception when the message is cut short or is not one */
	boolean next() {
		if (!in.hasRemaining()) {
			return false;
		}
		long key = varint();
		field = (int) (key >>> 3);
		number = 0;
		bytes = null;
		switch ((int) (key & 7)) {
			case VARINT -> number = varint();
			case BYTES -> {
				int length = Math.toIntExact(varint());
				bytes = in.slice(in.position(), length);
				in.position(in.position() + length);
			}
			case FIXED_64 -> in.position(in.position() + Long.BYTES);
			case FIXED_32 -> in.position(in.position() + Integer.BYTES);
			default -> throw new IllegalArgumentException("not a message: field " + field + " of kind " + (key & 7));
		}
		return true;
	}

	int field() {
		return field;
	}

	long number() {
		return number;
	}

	String text() {
		return bytes == null ? "" : StandardCharsets.UTF_8.decode(bytes.duplicate()).toString();
	}

	ProtoFields message() {
		return new ProtoFields(bytes == null ? ByteBuffer.allocate(0) : bytes.duplicate());
	}

	/** The number in a wrapper message (UInt32Value and the like): a wrapper that is there and empty holds 0. */
	long wrapped() {
		ProtoFields wrapper = message();
		long value = 0;
		while (wrapper.next()) {
			if (wrapper.field() == 1) {
				value = wrapper.number();
			}
		}
		return value;
	}

	private long varint() {
		long value = 0;
		for (int shift = 0; shift < Long.SIZE; shift += 7) {
			byte b = in.get();
			value |= (long) (b & 0x7f) << shift;
			if (b >= 0) {
				return value;
			}
		}
		throw new IllegalArgumentException("not a number");
	}
}
