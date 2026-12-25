package com.algotrade.orderservice.zerodha;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.security.internal.InternalClients;
import com.algotrade.security.internal.InternalHeaders;
import com.algotrade.security.internal.InternalHeaders.BrokerCall;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Through the execution gateway, which holds the whitelisted IP, reads the user's session itself and
 * passes Kite's answer back unchanged. Its {@value InternalHeaders#BROKER_CALL} header says what became
 * of the call.
 * <p>
 * With two gateways the first in the list is the active one. The next is asked only when nothing left
 * the one before: it could not be connected to, or it says NOT_SENT because it cannot serve (503). A
 * timeout or a dropped connection may have been acted on: no answer, and no second send.
 */
final class GatewayKite implements KiteRoute {

	private static final Logger log = LoggerFactory.getLogger(GatewayKite.class);
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final List<RestClient> gateways;

	/** @throws IllegalStateException without the service key */
	GatewayKite(ExecutionGatewayProperties properties, String broker) {
		this.gateways = properties.urls().stream()
				.map(url -> InternalClients.create(url.resolve("/internal/v1/brokers/" + broker), properties.internalApiKey(),
						properties.connectTimeout(), properties.readTimeout(), "Sending orders through the execution gateway"))
				.toList();
	}

	@Override
	public Reply call(long userId, KiteRequest request) {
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

	private static Reply once(RestClient gateway, long userId, KiteRequest request) {
		try {
			return KiteClient.exchange(gateway, request, h -> h.set(InternalHeaders.USER_ID, Long.toString(userId)),
					GatewayKite::read);
		} catch (RestClientException e) {
			return InternalClients.neverConnected(e)
					? new Reply.NotSent(ErrorCategory.BROKER_DOWN, "the execution gateway cannot be reached")
					: KiteClient.noAnswer(e);
		}
	}

	private static Reply read(int status, HttpHeaders headers, String body) {
		String outcome = headers.getFirst(InternalHeaders.BROKER_CALL);
		if (BrokerCall.ANSWERED.name().equals(outcome)) {
			return KiteClient.answer(status, body);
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
		try {
			String detail = KiteClient.text(JSON.readTree(body).path("detail"));
			if (detail != null) {
				return detail;
			}
		} catch (JacksonException e) {
			// not a problem body: the status says it
		}
		return "the execution gateway answered HTTP " + status;
	}
}
