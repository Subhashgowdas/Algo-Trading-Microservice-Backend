package com.algotrade.executiongateway;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.algotrade.executiongateway.NotSentException.Why;
import com.algotrade.security.brokersession.BrokerServiceProperties;
import com.algotrade.security.brokersession.BrokerServiceSessions;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessionException;
import com.algotrade.security.brokersession.BrokerSessions;
import com.algotrade.security.internal.InternalClients;

import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;

/**
 * One broker as this gateway reaches it: only the allowed calls, with the user's session (read from
 * broker-service, never given by the caller), one attempt each. The broker's answer goes back as it
 * came; its body and the session are never logged.
 */
class BrokerLink {

	/** The broker's answer, unread. */
	record Answer(int status, MediaType type, byte[] body) {}

	private static final Logger log = LoggerFactory.getLogger(BrokerLink.class);

	private final String code;
	private final GatewayProperties.Broker broker;
	private final RestClient rest;
	private final BrokerSessions sessions;
	private final RateLimiterRegistry orderRate;

	BrokerLink(String code, GatewayProperties.Broker broker, BrokerServiceProperties brokerService, Clock clock) {
		this.code = code;
		this.broker = broker;
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
				.connectTimeout(broker.connectTimeout())
				.followRedirects(HttpClient.Redirect.NEVER)
				.build());
		factory.setReadTimeout(broker.readTimeout());
		this.rest = RestClient.builder()
				.requestFactory(factory)
				.defaultHeaders(headers -> broker.headers().forEach(headers::set))
				.build();
		this.sessions = new BrokerServiceSessions(code, brokerService, clock);
		this.orderRate = RateLimiterRegistry.of(RateLimiterConfig.custom()
				.limitForPeriod(broker.ordersPerSecond())
				.limitRefreshPeriod(Duration.ofSeconds(1))
				.timeoutDuration(broker.maxWait())
				.build());
	}

	/**
	 * @param query the raw query string, or null
	 * @param body  empty when there is none
	 * @throws NotSentException  nothing reached the broker
	 * @throws NoAnswerException it may have
	 */
	Answer call(long userId, HttpMethod method, String path, String query, String contentType, byte[] body) {
		GatewayProperties.Allowed rule = broker.rule(method, path);
		if (rule == null) {
			log.warn("{} {} {} for user {} is not a call this gateway makes", code, method, path, userId);
			throw new NotSentException(Why.NOT_ALLOWED, "The gateway does not make this call: " + method + " " + path);
		}
		BrokerSession session = session(userId);
		if (rule.order() && !orderRate.rateLimiter(Long.toString(userId)).acquirePermission()) {
			log.error("{} {} {} for user {}: more than {} orders a second; not sent", code, method, path, userId,
					broker.ordersPerSecond());
			throw new NotSentException(Why.RATE_LIMITED, "More than " + broker.ordersPerSecond() + " orders a second");
		}
		long started = System.nanoTime();
		Answer answer;
		try {
			answer = send(session, method, path, query, contentType, body);
		} catch (RestClientException e) {
			String why = e.getMostSpecificCause().getClass().getSimpleName();
			boolean notSent = InternalClients.neverConnected(e);
			log.error("{} {} {} for user {}: {} after {} ms ({})", code, method, path, userId,
					notSent ? "cannot connect, nothing sent" : "NO ANSWER, it may have gone through", millis(started), why);
			if (notSent) {
				throw new NotSentException(Why.UNAVAILABLE, code + " cannot be reached from this gateway");
			}
			throw new NoAnswerException(code + " did not answer (" + why + ")");
		}
		if (answer.status() == 401 || answer.status() == 403) {
			sessions.forget(userId); // the login may have ended: ask broker-service again next time
		}
		if (answer.status() == 429 || answer.status() >= 500) {
			log.error("{} {} {} for user {}: HTTP {} in {} ms", code, method, path, userId, answer.status(), millis(started));
		} else if (method == HttpMethod.GET) {
			log.debug("{} {} {} for user {}: HTTP {} in {} ms", code, method, path, userId, answer.status(), millis(started));
		} else {
			log.info("{} {} {} for user {}: HTTP {} in {} ms", code, method, path, userId, answer.status(), millis(started));
		}
		return answer;
	}

	private BrokerSession session(long userId) {
		Optional<BrokerSession> session;
		try {
			session = sessions.find(userId);
		} catch (BrokerSessionException e) {
			log.error("{} session of user {} cannot be read: {}", code, userId, e.getMessage());
			throw new NotSentException(Why.UNAVAILABLE, "the " + code + " session could not be read (" + e.getMessage() + ")");
		}
		return session.orElseThrow(() -> new NotSentException(Why.NOT_LOGGED_IN, "Not logged in to " + code + " today"));
	}

	private Answer send(BrokerSession session, HttpMethod method, String path, String query, String contentType,
			byte[] body) {
		RestClient.RequestBodySpec request = rest.method(method)
				.uri(URI.create(broker.baseUrl() + path + (query == null ? "" : "?" + query)))
				.header(HttpHeaders.AUTHORIZATION, session.authorization(broker.authorization()));
		if (body.length > 0) {
			request.header(HttpHeaders.CONTENT_TYPE, contentType).body(body);
		}
		return request.exchange((req, res) -> new Answer(res.getStatusCode().value(), res.getHeaders().getContentType(),
				res.getBody().readAllBytes()));
	}

	private static long millis(long started) {
		return Duration.ofNanos(System.nanoTime() - started).toMillis();
	}
}
