package com.algotrade.orderservice.discipline;

/**
 * One rule's verdict on a plan; {@code message} says what was compared, in words. {@code code} is a
 * {@link CheckCode} name (kept as text: a plan's stored checks may carry codes no longer made).
 */
public record Check(String code, Layer layer, boolean passed, String message) {

	static Check pass(CheckCode code, String message) {
		return new Check(code.name(), code.layer(), true, message);
	}

	static Check fail(CheckCode code, String message) {
		return new Check(code.name(), code.layer(), false, message);
	}
}
