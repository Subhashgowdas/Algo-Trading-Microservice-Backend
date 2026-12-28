package com.algotrade.orderservice.broker.http;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.security.internal.InternalClients;
import com.algotrade.security.internal.InternalHeaders;
import com.algotrade.security.internal.InternalHeaders.BrokerCall;

/**
 * Through the execution gateway, which holds the whitelisted IP, reads the user's session itself and
 * passes the broker's answer back unchanged. Its {@value InternalHeaders#BROKER_CALL} header says what
 * became of the call.
 * <p>
 * With two gateways the first in the list is the active one. The next is asked only when nothing left
 * the one before: it could not be connected to, or it says NOT_SENT because it cannot serve (503). A
 * timeout or a dropped connection may have been acted on: no answer, and no second send.
 */
public final class GatewayRoute implements BrokerRoute {

	private static final Logger log = LoggerFactory.getLogger(GatewayRoute.class);

	private final List<RestClient> gateways;
	private final BrokerAnswers answers;

	/** @throws IllegalStateException without the service key */
	public GatewayRoute(ExecutionGatewayProperties properties, String brokerCode, BrokerAnswers answers) {
		this.gateways = properties.urls().stream()
				.map(url -> InternalClients.create(url.resolve("/internal/v1/brokers/" + brokerCode), properties.internalApiKey(),
						properties.connectTimeout(), properties.readTimeout(), "Sending orders through the execution gateway"))
				.toList();
		this.answers = answers;
	}

	@Override
	public Reply call(long userId, BrokerRequest request) {
		Reply.NotSent last = null;
		for (int i = 0; i < gateways.size(); i++) {
			Reply reply = once(gateways.get(i), userId, request);
			if (!(reply instanceof Reply.NotSent notSent) || notSent.why() != ErrorCategory.BROKER_DOWN) {
				return reply;
			}
			log.warn("Execution gateway {} of {} sent nothing: {}", i + 1, gateways.size(), notSent.detail());
			last = notSent;
		}
		return last;
	}

	private Reply once(RestClient gateway, long userId, BrokerRequest request) {
		try {
			return BrokerExchange.send(gateway, request, h -> h.set(InternalHeaders.USER_ID, Long.toString(userId)),
					this::read);
		} catch (RestClientException e) {
			return InternalClients.neverConnected(e)
					? new Reply.NotSent(ErrorCategory.BROKER_DOWN, "the execution gateway cannot be reached")
					: BrokerExchange.noAnswer(e);
		}
	}

	private Reply read(int status, HttpHeaders headers, String body) {
		String outcome = headers.getFirst(InternalHeaders.BROKER_CALL);
		if (BrokerCall.ANSWERED.name().equals(outcome)) {
			return answers.read(status, body);
		}
		// A refusal without the header is the gateway's own door (the service key): nothing was sent.
		if (BrokerCall.NOT_SENT.name().equals(outcome) || (outcome == null && status >= 400 && status < 500)) {
			return new Reply.NotSent(switch (status) {
				case 409 -> ErrorCategory.SESSION_EXPIRED;
				case 429 -> ErrorCategory.RATE_LIMITED;
				default -> ErrorCategory.BROKER_DOWN;
			}, detail(status, body));
		}
		return new Reply.NoAnswer(detail(status, body));
	}

	private static String detail(int status, String body) {
		JsonNode problem = BrokerJson.object(body);
		return BrokerJson.message(problem == null ? null : problem.path("detail"), "the execution gateway answered HTTP " + status);
	}
}
