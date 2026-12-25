package com.algotrade.orderservice.broker.model;

/** What a send (place or cancel) returned. Exactly one of three; never an exception. */
public sealed interface SendResult {

	/** The broker took it, under this id. */
	record Accepted(String brokerOrderId) implements SendResult {}

	/** The broker refused it, for certain. */
	record Rejected(ErrorCategory category, String message) implements SendResult {}

	/** No answer we can trust (timeout, connection reset, 5xx): it may have gone through. */
	record Unknown(String detail) implements SendResult {}
}
