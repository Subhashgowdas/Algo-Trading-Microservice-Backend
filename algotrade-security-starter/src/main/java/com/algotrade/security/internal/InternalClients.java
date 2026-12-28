package com.algotrade.security.internal;

import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import com.algotrade.security.web.RequestIdFilter;

/**
 * Clients of other AlgoTrade services' internal APIs: the service key on every call, the current
 * request id passed on (one id ties the log lines of every service), short timeouts, no redirects.
 */
public final class InternalClients {

	private InternalClients() {}

	/** Long enough to be the shared service key (INTERNAL_API_KEY). */
	public static boolean usableKey(String key) {
		return key != null && key.trim().length() >= InternalApiProperties.MIN_KEY_LENGTH;
	}

	/**
	 * @param usedFor what needs the client, for the message when the key is missing
	 * @throws IllegalStateException without a usable service key, so a service does not start half-configured
	 */
	public static RestClient create(URI url, String key, Duration connectTimeout, Duration readTimeout, String usedFor) {
		if (!usableKey(key)) {
			throw new IllegalStateException(usedFor + " needs INTERNAL_API_KEY (at least "
					+ InternalApiProperties.MIN_KEY_LENGTH + " characters, the same value in every service)");
		}
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
				// Plain HTTP inside the network: no HTTP/2 upgrade attempt (unreliable on some servers).
				.version(HttpClient.Version.HTTP_1_1)
				.followRedirects(HttpClient.Redirect.NEVER)
				.connectTimeout(connectTimeout)
				.build());
		factory.setReadTimeout(readTimeout);
		return RestClient.builder()
				.baseUrl(url.toString())
				.requestFactory(factory)
				.defaultHeader(InternalHeaders.INTERNAL_KEY, key.trim())
				.requestInterceptor((request, body, execution) -> {
					String requestId = RequestIdFilter.current();
					if (requestId != null) {
						request.getHeaders().set(RequestIdFilter.HEADER, requestId);
					}
					return execution.execute(request, body);
				})
				.build();
	}

	public static RestClient create(URI url, String key, Duration timeout, String usedFor) {
		return create(url, key, timeout, timeout, usedFor);
	}

	/**
	 * Did this call fail before a connection was made? Then nothing was sent, and it can be refused or
	 * tried elsewhere; any other failure (timeout, reset) may have been acted on.
	 */
	public static boolean neverConnected(Throwable failure) {
		for (Throwable t = failure; t != null; t = t.getCause()) {
			if (t instanceof ConnectException || t instanceof HttpConnectTimeoutException
					|| t instanceof UnresolvedAddressException) {
				return true;
			}
		}
		return false;
	}
}
