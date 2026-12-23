package com.algotrade.broker_service.brokerAdapter.core;

/**
 * Keys of the broker metadata document (the admin's broker JSON) that adapters look up. Only the
 * login endpoints are called from broker-service; the document's other endpoint groups (orders,
 * portfolio, gtt, market_data) are kept in the document but used by nothing here.
 */
public final class GenericBrokerMetadata {

	private GenericBrokerMetadata() {}

	/** Top-level endpoint group names. */
	public static final class EndpointGroup {
		private EndpointGroup() {}

		public static final String AUTH = "auth";
	}

	/** Endpoint names within a group. */
	public static final class EndpointAction {
		private EndpointAction() {}

		public static final String TOKEN_EXCHANGE = "token_exchange";
		public static final String LOGOUT = "logout";
	}
}
