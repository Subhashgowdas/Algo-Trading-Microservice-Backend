package com.algotrade.orderservice.broker.http;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.algotrade.orderservice.broker.http.BrokerAnswers.Meaning;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * Straight to the broker with the user's session: local development, or order-service itself on the
 * whitelisted IP. A session the broker refuses is forgotten, so the next call asks broker-service again.
 */
public final class DirectRoute implements BrokerRoute {

	/**
	 * Where the broker is and how it is called.
	 *
	 * @param authorization its Authorization header, with {@code {apiKey}} and {@code {accessToken}}
	 * @param headers       sent with every call
	 */
	public record Address(URI baseUrl, String authorization, Map<String, String> headers, Duration connectTimeout,
			Duration readTimeout) {}

	private final RestClient rest;
	private final String authorization;
	private final BrokerSessions sessions;
	private final BrokerAnswers answers;

	public DirectRoute(Address address, BrokerSessions sessions, BrokerAnswers answers) {
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
				.connectTimeout(address.connectTimeout())
				.followRedirects(HttpClient.Redirect.NEVER)
				.build());
		factory.setReadTimeout(address.readTimeout());
		this.rest = RestClient.builder()
				.baseUrl(address.baseUrl().toString())
				.requestFactory(factory)
				.defaultHeaders(headers -> address.headers().forEach(headers::set))
				.build();
		this.authorization = address.authorization();
		this.sessions = sessions;
		this.answers = answers;
	}

	@Override
	public Reply call(long userId, BrokerRequest request) {
		Optional<BrokerSession> session;
		try {
			session = sessions.find(userId);
		} catch (RuntimeException e) {
			return new Reply.NotSent(ErrorCategory.BROKER_DOWN,
					"the " + answers.broker() + " session could not be read (" + e.getMessage() + ")");
		}
		if (session.isEmpty()) {
			return new Reply.NotSent(ErrorCategory.SESSION_EXPIRED, "not logged in to " + answers.broker() + " today");
		}
		String token = session.get().authorization(authorization);
		Reply reply;
		try {
			reply = BrokerExchange.send(rest, request, h -> h.set(HttpHeaders.AUTHORIZATION, token),
					(status, headers, body) -> answers.read(status, body));
		} catch (RestClientException e) {
			return BrokerExchange.noAnswer(e);
		}
		if (reply instanceof Reply.Failed failed && answers.meaning(failed) == Meaning.LOGIN_ENDED) {
			sessions.forget(userId);
		}
		return reply;
	}
}
