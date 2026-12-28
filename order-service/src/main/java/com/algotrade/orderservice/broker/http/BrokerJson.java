package com.algotrade.orderservice.broker.http;

import java.math.BigDecimal;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reading and writing the values brokers send as JSON, written once. */
public final class BrokerJson {

	private static final int MAX_MESSAGE = 300;
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private BrokerJson() {}

	/** The answer as an object, or null when it is not one (a proxy's error page, a cut-off body). */
	public static JsonNode object(String body) {
		try {
			JsonNode root = JSON.readTree(body);
			return root != null && root.isObject() ? root : null;
		} catch (JacksonException e) {
			return null;
		}
	}

	/** The value as text; null when it is missing or null. */
	public static String text(JsonNode node) {
		return node == null || node.isMissingNode() || node.isNull() ? null : node.asString();
	}

	/** A broker's message at a length worth storing, or {@code otherwise} when it gave none. */
	public static String message(JsonNode node, String otherwise) {
		String message = text(node);
		if (message == null || message.isBlank()) {
			return otherwise;
		}
		return message.length() <= MAX_MESSAGE ? message : message.substring(0, MAX_MESSAGE) + "…";
	}

	/** A number sent as a JSON number, or null. */
	public static BigDecimal number(JsonNode node) {
		return node.isNumber() ? new BigDecimal(node.asString()) : null;
	}

	/** A positive number, sent as a number or as text; else null (missing, not a number, zero or less). */
	public static BigDecimal positive(JsonNode node) {
		String text = text(node);
		if (text == null || text.isBlank()) {
			return null;
		}
		try {
			BigDecimal value = new BigDecimal(text);
			return value.signum() > 0 ? value : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** Whether the broker's price is this one. */
	public static boolean same(JsonNode node, BigDecimal value) {
		BigDecimal read = positive(node);
		return read != null && value != null && read.compareTo(value) == 0;
	}

	/** A price as brokers take it; throws with {@code missing} when there is none. */
	public static String price(BigDecimal price, String missing) {
		if (price == null || price.signum() <= 0) {
			throw new IllegalArgumentException(missing);
		}
		return price.stripTrailingZeros().toPlainString();
	}
}
