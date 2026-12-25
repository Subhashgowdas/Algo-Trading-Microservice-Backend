package com.algotrade.security.internal;

/** The internal API between AlgoTrade services: its headers and its paths. */
public final class InternalHeaders {

	/** The shared service key, sent by the calling service on every internal call. */
	public static final String INTERNAL_KEY = "X-Internal-Key";

	/** The user a call is made for, where the path or query does not say it (execution-gateway). */
	public static final String USER_ID = "X-User-Id";

	/**
	 * execution-gateway's answer: what became of the broker call, a {@link BrokerCall}. A caller that
	 * does not find it was not answered by the gateway itself.
	 */
	public static final String BROKER_CALL = "X-Broker-Call";

	/** Every internal endpoint lives under this path; never reached from a browser. */
	public static final String PATHS = "/internal/**";

	/** What became of a call the execution gateway was asked to make. */
	public enum BrokerCall {
		/** The broker answered: its status and body, unchanged. */
		ANSWERED,
		/** Nothing left the gateway: safe to refuse, or to ask the other gateway. */
		NOT_SENT,
		/** It may have reached the broker: unknown, never sent again. */
		NO_ANSWER
	}

	private InternalHeaders() {}
}
