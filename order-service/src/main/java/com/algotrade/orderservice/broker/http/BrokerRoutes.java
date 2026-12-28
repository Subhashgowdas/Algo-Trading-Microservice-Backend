package com.algotrade.orderservice.broker.http;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.security.brokersession.BrokerSessions;

/** Which way a broker's calls go here: through the execution gateway when one is set, else straight there. */
public final class BrokerRoutes {

	private static final Logger log = LoggerFactory.getLogger(BrokerRoutes.class);

	private BrokerRoutes() {}

	public static BrokerRoute of(String brokerCode, DirectRoute.Address address, BrokerSessions sessions,
			BrokerAnswers answers, ExecutionGatewayProperties gateway) {
		log.info("{} calls go {}", answers.broker(), gateway.enabled() ? "through the execution gateway: " + gateway.urls()
				: "straight to " + address.baseUrl() + " (no app.execution-gateway.urls)");
		return gateway.enabled() ? new GatewayRoute(gateway, brokerCode, answers)
				: new DirectRoute(address, sessions, answers);
	}
}
