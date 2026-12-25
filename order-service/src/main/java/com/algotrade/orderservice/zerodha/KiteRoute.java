package com.algotrade.orderservice.zerodha;

import com.algotrade.orderservice.broker.model.ErrorCategory;

import tools.jackson.databind.JsonNode;

/**
 * The way a call takes to Kite: straight there ({@link DirectKite}), or through the execution gateway
 * on the whitelisted IP ({@link GatewayKite}). One call, one answer, never a retry of something that
 * may have been acted on; nothing is thrown.
 */
interface KiteRoute {

	Reply call(long userId, KiteRequest request);

	/** What Kite said, or that it said nothing we can trust; {@link KiteCalls} decides what each means. */
	sealed interface Reply {

		/** {@code status: success}; {@code data} as Kite sent it. */
		record Ok(JsonNode data) implements Reply {}

		/** Kite answered with an error: {@code errorType} is Kite's exception name, null if none was given. */
		record Failed(int httpStatus, String errorType, String message) implements Reply {}

		/** Timeout, reset connection, or an answer that cannot be read: the request may have been acted on. */
		record NoAnswer(String detail) implements Reply {}

		/** Nothing reached Kite: no login today, the login or the gateway cannot be reached, a limit. */
		record NotSent(ErrorCategory why, String detail) implements Reply {}
	}
}
