package com.algotrade.orderservice.zerodha;

import java.net.http.HttpClient;
import java.util.Optional;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * Straight to Kite with the user's session: local development, or order-service itself on the
 * whitelisted IP. A session Kite refuses is forgotten, so the next call asks broker-service again.
 */
final class DirectKite implements KiteRoute {

	private static final String AUTHORIZATION = "token {apiKey}:{accessToken}";

	private final RestClient rest;
	private final BrokerSessions sessions;

	DirectKite(ZerodhaProperties properties, BrokerSessions sessions) {
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(properties.connectTimeout())
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(properties.readTimeout());
		this.rest = RestClient.builder()
				.baseUrl(properties.baseUrl().toString())
				.requestFactory(factory)
				.defaultHeader("X-Kite-Version", "3")
				.build();
		this.sessions = sessions;
	}

	@Override
	public Reply call(long userId, KiteRequest request) {
		Optional<BrokerSession> session;
		try {
			session = sessions.find(userId);
		} catch (RuntimeException e) {
			return new Reply.NotSent(ErrorCategory.BROKER_DOWN, "the Zerodha session could not be read (" + e.getMessage() + ")");
		}
		if (session.isEmpty()) {
			return new Reply.NotSent(ErrorCategory.SESSION_EXPIRED, "not logged in to Zerodha today");
		}
		String authorization = session.get().authorization(AUTHORIZATION);
		Reply reply;
		try {
			reply = KiteClient.exchange(rest, request, h -> h.set("Authorization", authorization),
					(status, headers, body) -> KiteClient.answer(status, body));
		} catch (RestClientException e) {
			return KiteClient.noAnswer(e);
		}
		if (reply instanceof Reply.Failed failed && Kite.TOKEN_EXCEPTION.equals(failed.errorType())) {
			sessions.forget(userId);
		}
		return reply;
	}
}
