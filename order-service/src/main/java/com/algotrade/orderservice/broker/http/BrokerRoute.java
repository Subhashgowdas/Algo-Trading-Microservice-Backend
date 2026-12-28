package com.algotrade.orderservice.broker.http;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.model.ErrorCategory;

/**
 * The way a call takes to a broker: straight there ({@link DirectRoute}), or through the execution
 * gateway on the whitelisted IP ({@link GatewayRoute}). One call, one answer, never a retry of
 * something that may have been acted on; nothing is thrown.
 */
public interface BrokerRoute {

	Reply call(long userId, BrokerRequest request);

	/** What the broker said, or that it said nothing we can trust; {@link BrokerCalls} decides what each means. */
	sealed interface Reply {

		/** A success, with its content. */
		record Ok(JsonNode data) implements Reply {}

		/** The broker answered with an error: {@code code} is its own name or number for it, null if none was given. */
		record Failed(int httpStatus, String code, String message) implements Reply {}

		/** Timeout, reset connection, or an answer that cannot be read or trusted: the request may have been acted on. */
		record NoAnswer(String detail) implements Reply {}

		/** Nothing reached the broker: no login today, the login or the gateway cannot be reached, a limit. */
		record NotSent(ErrorCategory why, String detail) implements Reply {}
	}
}
