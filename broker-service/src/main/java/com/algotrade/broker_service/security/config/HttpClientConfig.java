package com.algotrade.broker_service.security.config;

import org.apache.hc.client5.http.ConnectionKeepAliveStrategy;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.DefaultConnectionKeepAliveStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.pool.PoolConcurrencyPolicy;
import org.apache.hc.core5.pool.PoolReusePolicy;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Enterprise low-latency HTTP transport configuration for broker-service.
 *
 * Pool isolation strategy (3 dedicated pools):
 *  1. brokerRestClient   : Hot-path order placement, cancel/modify, quotes, portfolio (3s read timeout)
 *  2. bulkDataRestClient : Heavy daily /instruments CSV downloads & historical candles (30s read timeout)
 *  3. internalRestClient : Internal auth-service credential lookups (1.5s read timeout)
 *
 * Production safeguards built in:
 *  - PoolReusePolicy.LIFO + PoolConcurrencyPolicy.LAX: reuses the hottest warm TLS socket first
 *    with minimal lock contention, avoiding 60-150ms cold TCP/TLS handshake spikes.
 *  - Header-respecting Keep-Alive: honors shorter broker Keep-Alive headers (clamped to our max)
 *    so we never reuse a socket after the broker's load balancer closes it.
 *  - Background eviction of expired & idle sockets + 2s inactivity validation prevents
 *    NoHttpResponseException errors after quiet market windows.
 *  - disableAutomaticRetries(): guarantees Apache HttpClient never silently re-fires a timed-out
 *    POST /orders request (eliminates transport-level duplicate orders).
 *  - Strips unused middleware (cookies, redirects, auth caching, Expect-100) from the hot path.
 */
@Configuration
public class HttpClientConfig {

	// ───────────────────────────────────────────────────────────────
	// 1. Hot-Path External Broker Pool (Orders, Portfolio, Quotes)
	// ───────────────────────────────────────────────────────────────

	@Bean(name = "brokerHttpClient", destroyMethod = "close")
	public CloseableHttpClient brokerHttpClient(
			@Value("${app.http.broker.max-total:300}") int maxTotal,
			@Value("${app.http.broker.max-per-route:150}") int maxPerRoute,
			@Value("${app.http.broker.connect-timeout-ms:1500}") long connectTimeoutMs,
			@Value("${app.http.broker.pool-acquire-timeout-ms:200}") long poolAcquireTimeoutMs,
			@Value("${app.http.broker.response-timeout-ms:3000}") long responseTimeoutMs,
			@Value("${app.http.broker.max-keep-alive-seconds:30}") long maxKeepAliveSeconds,
			@Value("${app.http.broker.idle-evict-seconds:20}") long idleEvictSeconds) {

		return buildLowLatencyHttpClient(
				maxTotal,
				maxPerRoute,
				connectTimeoutMs,
				poolAcquireTimeoutMs,
				responseTimeoutMs,
				maxKeepAliveSeconds,
				idleEvictSeconds
		);
	}

	@Bean(name = "brokerRestClient")
	public RestClient brokerRestClient(@Qualifier("brokerHttpClient") CloseableHttpClient brokerHttpClient) {
		return RestClient.builder()
				.requestFactory(new HttpComponentsClientHttpRequestFactory(brokerHttpClient))
				.build();
	}

	// ───────────────────────────────────────────────────────────────
	// 2. Bulk Market Data Pool (Instrument Master CSV & Historical)
	// ───────────────────────────────────────────────────────────────

	@Bean(name = "bulkDataHttpClient", destroyMethod = "close")
	public CloseableHttpClient bulkDataHttpClient(
			@Value("${app.http.bulk.max-total:50}") int maxTotal,
			@Value("${app.http.bulk.max-per-route:25}") int maxPerRoute,
			@Value("${app.http.bulk.connect-timeout-ms:2000}") long connectTimeoutMs,
			@Value("${app.http.bulk.pool-acquire-timeout-ms:500}") long poolAcquireTimeoutMs,
			@Value("${app.http.bulk.response-timeout-ms:30000}") long responseTimeoutMs,
			@Value("${app.http.bulk.max-keep-alive-seconds:30}") long maxKeepAliveSeconds,
			@Value("${app.http.bulk.idle-evict-seconds:20}") long idleEvictSeconds) {

		return buildLowLatencyHttpClient(
				maxTotal,
				maxPerRoute,
				connectTimeoutMs,
				poolAcquireTimeoutMs,
				responseTimeoutMs,
				maxKeepAliveSeconds,
				idleEvictSeconds
		);
	}

	@Bean(name = "bulkDataRestClient")
	public RestClient bulkDataRestClient(@Qualifier("bulkDataHttpClient") CloseableHttpClient bulkDataHttpClient) {
		return RestClient.builder()
				.requestFactory(new HttpComponentsClientHttpRequestFactory(bulkDataHttpClient))
				.build();
	}

	// ───────────────────────────────────────────────────────────────
	// 3. Internal Microservice Pool (auth-service Lookups)
	// ───────────────────────────────────────────────────────────────

	@Bean(name = "internalHttpClient", destroyMethod = "close")
	public CloseableHttpClient internalHttpClient(
			@Value("${app.http.internal.max-total:100}") int maxTotal,
			@Value("${app.http.internal.max-per-route:50}") int maxPerRoute,
			@Value("${app.http.internal.connect-timeout-ms:500}") long connectTimeoutMs,
			@Value("${app.http.internal.pool-acquire-timeout-ms:150}") long poolAcquireTimeoutMs,
			@Value("${app.http.internal.response-timeout-ms:1500}") long responseTimeoutMs,
			@Value("${app.http.internal.max-keep-alive-seconds:60}") long maxKeepAliveSeconds,
			@Value("${app.http.internal.idle-evict-seconds:45}") long idleEvictSeconds) {

		return buildLowLatencyHttpClient(
				maxTotal,
				maxPerRoute,
				connectTimeoutMs,
				poolAcquireTimeoutMs,
				responseTimeoutMs,
				maxKeepAliveSeconds,
				idleEvictSeconds
		);
	}

	@Bean(name = "internalRestClient")
	public RestClient internalRestClient(@Qualifier("internalHttpClient") CloseableHttpClient internalHttpClient) {
		return RestClient.builder()
				.requestFactory(new HttpComponentsClientHttpRequestFactory(internalHttpClient))
				.build();
	}

	// ───────────────────────────────────────────────────────────────
	// Shared Low-Latency Client Builder
	// ───────────────────────────────────────────────────────────────

	private CloseableHttpClient buildLowLatencyHttpClient(
			int maxTotal,
			int maxPerRoute,
			long connectTimeoutMs,
			long poolAcquireTimeoutMs,
			long responseTimeoutMs,
			long maxKeepAliveSeconds,
			long idleEvictSeconds) {

		SocketConfig socketConfig = SocketConfig.custom()
				.setTcpNoDelay(true)
				.setSoKeepAlive(true)
				.setSoTimeout(Timeout.ofMilliseconds(responseTimeoutMs))
				.build();

		ConnectionConfig connectionConfig = ConnectionConfig.custom()
				.setConnectTimeout(Timeout.ofMilliseconds(connectTimeoutMs))
				.setSocketTimeout(Timeout.ofMilliseconds(responseTimeoutMs))
				.setValidateAfterInactivity(TimeValue.ofSeconds(2))
				.setTimeToLive(TimeValue.ofMinutes(5))
				.build();

		PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
				.setPoolConcurrencyPolicy(PoolConcurrencyPolicy.LAX)
				.setConnPoolPolicy(PoolReusePolicy.LIFO)
				.setMaxConnTotal(maxTotal)
				.setMaxConnPerRoute(maxPerRoute)
				.setDefaultSocketConfig(socketConfig)
				.setDefaultConnectionConfig(connectionConfig)
				.build();

		RequestConfig requestConfig = RequestConfig.custom()
				.setConnectionRequestTimeout(Timeout.ofMilliseconds(poolAcquireTimeoutMs))
				.setResponseTimeout(Timeout.ofMilliseconds(responseTimeoutMs))
				.setExpectContinueEnabled(false)
				.setRedirectsEnabled(false)
				.build();

		return HttpClients.custom()
				.setConnectionManager(connectionManager)
				.setDefaultRequestConfig(requestConfig)
				.setKeepAliveStrategy(boundedKeepAliveStrategy(maxKeepAliveSeconds))
				.evictExpiredConnections()
				.evictIdleConnections(TimeValue.ofSeconds(idleEvictSeconds))
				.disableAutomaticRetries()
				.disableCookieManagement()
				.disableRedirectHandling()
				.disableAuthCaching()
				.build();
	}

	/**
	 * Honors the broker's Keep-Alive header when shorter than maxKeepAliveSeconds,
	 * and falls back to maxKeepAliveSeconds when no header is returned.
	 */
	private ConnectionKeepAliveStrategy boundedKeepAliveStrategy(long maxKeepAliveSeconds) {
		TimeValue maxKeepAlive = TimeValue.ofSeconds(maxKeepAliveSeconds);
		return (response, context) -> {
			TimeValue serverKeepAlive = DefaultConnectionKeepAliveStrategy.INSTANCE
					.getKeepAliveDuration(response, context);
			if (TimeValue.isPositive(serverKeepAlive) && serverKeepAlive.compareTo(maxKeepAlive) < 0) {
				return serverKeepAlive;
			}
			return maxKeepAlive;
		};
	}
}