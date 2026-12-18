package com.algotrade.orderservice.discipline;

/** One rule's verdict on a plan; {@code message} says what was compared, in words. */
public record Check(String code, Layer layer, boolean passed, String message) {

	static Check pass(String code, Layer layer, String message) {
		return new Check(code, layer, true, message);
	}

	static Check fail(String code, Layer layer, String message) {
		return new Check(code, layer, false, message);
	}
}
