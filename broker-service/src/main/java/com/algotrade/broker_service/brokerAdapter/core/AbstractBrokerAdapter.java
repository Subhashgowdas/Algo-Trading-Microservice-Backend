package com.algotrade.broker_service.brokerAdapter.core;

import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.algotrade.broker_service.brokerAdapter.BrokerAdapter;
import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.EndpointSpec;
import com.algotrade.broker_service.dto.BrokerMetaDataConfig;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.algotrade.broker_service.model.CancelOrderRequest;
import com.algotrade.broker_service.model.ConvertPositionRequest;
import com.algotrade.broker_service.model.GttOrderRequest;
import com.algotrade.broker_service.model.ModifyOrderRequest;
import com.algotrade.broker_service.model.OrderRequest;
import com.algotrade.broker_service.service.BrokerRegistryService;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Enterprise Template-Method base class for all broker adapters
 * (Zerodha, Upstox, Dhan, Fyers, Angel One, etc.).
 *
 * Centralizes all cross-cutting execution infrastructure so concrete broker
 * subclasses stay thin, stateless, and focused purely on payload mapping:
 *  - O(1) {@link CompiledBrokerConfig} synced automatically with {@link BrokerRegistryService}
 *  - Endpoint-driven execution ({@link #executeEndpoint}): reads HttpMethod, URL template,
 *    RateLimitBucket, and HOT (3s) vs BULK (30s) HTTP pool directly from DB metadata
 *  - Automatic per-broker Resilience4j routing via {@link BrokerResilienceRegistry}
 *    (GET -> Retry + RateLimiter + CircuitBreaker; POST/PUT/DELETE -> RateLimiter + CircuitBreaker, zero retry)
 *  - Sub-millisecond pre-trade validation via {@link OrderRuleValidator}
 *  - Hot-path latency tracking (> 50 ms slow-call warnings) and query-stripped error logs
 */
public abstract class AbstractBrokerAdapter implements BrokerAdapter {

	private static final long SLOW_CALL_THRESHOLD_MS = 50L;

	protected final Logger log = LoggerFactory.getLogger(getClass());

	protected final RestClient brokerRestClient;
	protected final RestClient bulkDataRestClient;
	protected final ObjectMapper objectMapper;
	protected final BrokerRegistryService brokerRegistryService;
	protected final BrokerResilienceRegistry resilienceRegistry;

	private final AtomicReference<CompiledBrokerConfig> compiledConfigRef = new AtomicReference<>();

	protected AbstractBrokerAdapter(
			RestClient brokerRestClient,
			RestClient bulkDataRestClient,
			ObjectMapper objectMapper,
			BrokerRegistryService brokerRegistryService,
			BrokerResilienceRegistry resilienceRegistry) {
		this.brokerRestClient = Objects.requireNonNull(brokerRestClient, "brokerRestClient must not be null");
		this.bulkDataRestClient = Objects.requireNonNull(bulkDataRestClient, "bulkDataRestClient must not be null");
		this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
		this.brokerRegistryService = Objects.requireNonNull(brokerRegistryService, "brokerRegistryService must not be null");
		this.resilienceRegistry = Objects.requireNonNull(resilienceRegistry, "resilienceRegistry must not be null");
	}

	// ───────────────────────────────────────────────────────────────
	// Subclass Hooks (Broker-Specific Auth Headers & 4xx Error Mapping)
	// ───────────────────────────────────────────────────────────────

	/**
	 * Attach broker-specific authentication and API version headers.
	 * Subclasses must NEVER log credentials or secrets.
	 */
	protected abstract void applyAuthHeaders(HttpHeaders headers, BrokerCredentials credentials);

	/**
	 * Translate a broker-specific HTTP 4xx error payload into a canonical {@link BrokerException}.
	 */
	protected abstract BrokerException mapBrokerError(int httpStatusCode, String rawErrorBody, String correlationId);

	// ───────────────────────────────────────────────────────────────
	// O(1) Compiled Metadata, Dictionary & Pre-Trade Validation Helpers
	// ───────────────────────────────────────────────────────────────

	/**
	 * Returns the compiled immutable config for this broker, recompiling only when
	 * BrokerRegistryService refreshes the underlying BrokerMetaDataConfig instance.
	 */
	protected final CompiledBrokerConfig config() {
		BrokerMetaDataConfig raw = brokerRegistryService.getBroker(getBrokerName());
		CompiledBrokerConfig current = compiledConfigRef.get();
		if (current != null && current.isCompiledFrom(raw)) {
			return current;
		}
		CompiledBrokerConfig recompiled = CompiledBrokerConfig.compile(raw);
		compiledConfigRef.set(recompiled);
		return recompiled;
	}

	protected final String toBroker(String category, String canonicalValue) {
		return config().dictionary().toBroker(category, canonicalValue, getBrokerName());
	}

	protected final String toCanonical(String category, String brokerValue) {
		return config().dictionary().toCanonical(category, brokerValue);
	}

	protected final void validateOrder(OrderRequest request) {
		OrderRuleValidator.validateOrder(request, config());
	}

	protected final void validateModifyOrder(ModifyOrderRequest request) {
		OrderRuleValidator.validateModifyOrder(request, config());
	}

	protected final void validateCancelOrder(CancelOrderRequest request) {
		OrderRuleValidator.validateCancelOrder(request, config());
	}

	protected final void validateConvertPosition(ConvertPositionRequest request) {
		OrderRuleValidator.validateConvertPosition(request, config());
	}

	protected final void validateGttOrder(GttOrderRequest request) {
		OrderRuleValidator.validateGttOrder(request, config());
	}

	// ───────────────────────────────────────────────────────────────
	// Endpoint-Driven Execution Engine (Dynamic Method, Pool & Resilience)
	// ───────────────────────────────────────────────────────────────

	protected final JsonNode executeEndpoint(String group, String action, BrokerCredentials credentials) {
		return executeEndpoint(group, action, Map.of(), Map.of(), null, null, credentials, null);
	}

	protected final JsonNode executeEndpoint(
			String group,
			String action,
			Map<String, ?> pathVars,
			BrokerCredentials credentials) {
		return executeEndpoint(group, action, pathVars, Map.of(), null, null, credentials, null);
	}

	protected final JsonNode executeEndpoint(
			String group,
			String action,
			Map<String, ?> pathVars,
			Map<String, ?> queryParams,
			Object body,
			MediaType contentType,
			BrokerCredentials credentials,
			String correlationId) {

		String rawResponse = executeEndpointRaw(
				group, action, pathVars, queryParams, body, contentType, credentials, correlationId);
		return parseJson(rawResponse, correlationId);
	}

	/**
	 * Executes a configured endpoint and returns the raw response body (String).
	 * Automatically selects HOT vs BULK RestClient, RateLimitBucket, and Read vs Write Resilience4j guard.
	 */
	protected final String executeEndpointRaw(
			String group,
			String action,
			Map<String, ?> pathVars,
			Map<String, ?> queryParams,
			Object body,
			MediaType contentType,
			BrokerCredentials credentials,
			String correlationId) {

		Objects.requireNonNull(credentials, "BrokerCredentials must not be null");
		CompiledBrokerConfig cfg = config();
		EndpointSpec spec = cfg.requireEndpoint(group, action);

		String url = appendQueryParams(spec.resolveUrl(pathVars, cfg.brokerCode()), queryParams);
		RestClient client = spec.useBulkPool() ? bulkDataRestClient : brokerRestClient;
		HttpMethod method = spec.httpMethod();

		Supplier<String> httpCall = () -> invokeHttp(
				client, method, url, body, contentType,
				headers -> applyAuthHeaders(headers, credentials),
				spec.useBulkPool(), correlationId);

		return HttpMethod.GET.equals(method)
				? resilienceRegistry.executeRead(cfg, spec.rateLimitBucket(), correlationId, httpCall)
						: resilienceRegistry.executeWrite(cfg, spec.rateLimitBucket(), correlationId, httpCall);
	}

	/**
	 * Executes an unauthenticated configured endpoint (e.g., OAuth auth.token_exchange)
	 * protected by per-broker RateLimiter and CircuitBreaker.
	 */
	protected final JsonNode executeUnauthenticatedEndpoint(
			String group,
			String action,
			Object body,
			MediaType contentType,
			Map<String, String> extraHeaders) {

		CompiledBrokerConfig cfg = config();
		EndpointSpec spec = cfg.requireEndpoint(group, action);
		String url = spec.resolveUrl(Map.of(), cfg.brokerCode());
		HttpMethod method = spec.httpMethod();

		Supplier<String> httpCall = () -> invokeHttp(
				brokerRestClient, method, url, body, contentType,
				headers -> {
					if (extraHeaders != null) {
						extraHeaders.forEach(headers::set);
					}
				},
				false, null);

		String rawResponse = resilienceRegistry.executeWrite(cfg, spec.rateLimitBucket(), null, httpCall);
		return parseJson(rawResponse, null);
	}

	// ───────────────────────────────────────────────────────────────
	// Low-Level HTTP Execution, Latency Tracking & Error Translation
	// ───────────────────────────────────────────────────────────────

	private String invokeHttp(
			RestClient client,
			HttpMethod method,
			String url,
			Object body,
			MediaType contentType,
			java.util.function.Consumer<HttpHeaders> headerConfigurer,
			boolean isBulkCall,
			String correlationId) {

		long startNanos = System.nanoTime();
		try {
			RestClient.RequestBodySpec spec = client.method(method)
					.uri(url)
					.headers(headerConfigurer);

			if (contentType != null) {
				spec = spec.contentType(contentType);
			}
			if (body != null) {
				spec = spec.body(body);
			}

			String responseBody = spec.retrieve()
					.onStatus(status -> status.isError(), (req, res) -> {
						int statusCode = res.getStatusCode().value();
						String errorBody = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
						throw translateHttpError(statusCode, errorBody, correlationId);
					})
					.body(String.class);

			recordLatency(method, url, startNanos, isBulkCall);

			if (responseBody == null || responseBody.isBlank()) {
				throw BrokerException.builder(
						ErrorCode.INTERNAL_ERROR,
						"Broker " + getBrokerName() + " returned an empty response body")
				.brokerCode(getBrokerName())
				.correlationId(correlationId)
				.build();
			}

			return responseBody;

		} catch (BrokerException ex) {
			throw ex;
		} catch (Exception ex) {
			throw translateTransportException(ex, method, url, correlationId);
		}
	}

	private BrokerException translateHttpError(int statusCode, String rawBody, String correlationId) {
		if (statusCode == 429) {
			return BrokerException.builder(
					ErrorCode.RATE_LIMIT_EXCEEDED,
					"Broker " + getBrokerName() + " rate limit exceeded (HTTP 429)")
					.brokerCode(getBrokerName())
					.brokerRawMessage(rawBody)
					.correlationId(correlationId)
					.httpStatusCode(statusCode)
					.build();
		}
		if (statusCode >= 500) {
			return BrokerException.builder(
					ErrorCode.BROKER_UNAVAILABLE,
					"Broker " + getBrokerName() + " upstream error (HTTP " + statusCode + ")")
					.brokerCode(getBrokerName())
					.brokerRawMessage(rawBody)
					.correlationId(correlationId)
					.httpStatusCode(statusCode)
					.build();
		}
		BrokerException mapped = mapBrokerError(statusCode, rawBody, correlationId);
		if (mapped != null) {
			return mapped;
		}
		return BrokerException.builder(
				ErrorCode.INTERNAL_ERROR,
				"Broker " + getBrokerName() + " returned HTTP " + statusCode)
				.brokerCode(getBrokerName())
				.brokerRawMessage(rawBody)
				.correlationId(correlationId)
				.httpStatusCode(statusCode)
				.build();
	}

	private BrokerException translateTransportException(
			Exception ex,
			HttpMethod method,
			String url,
			String correlationId) {

		if (ex.getCause() instanceof BrokerException brokerEx) {
			return brokerEx;
		}

		if (ex instanceof ResourceAccessException) {
			boolean isTimeout = hasCause(ex, SocketTimeoutException.class);
			ErrorCode code = isTimeout ? ErrorCode.NETWORK_TIMEOUT : ErrorCode.BROKER_UNAVAILABLE;
			String msg = isTimeout
					? "Timeout waiting for " + getBrokerName() + " response on " + method + " " + stripQuery(url)
					: "Unable to connect to " + getBrokerName() + " on " + method + " " + stripQuery(url);
			log.error("{} (correlationId={})", msg, correlationId, ex);
			return BrokerException.builder(code, msg)
					.brokerCode(getBrokerName())
					.correlationId(correlationId)
					.cause(ex)
					.build();
		}

		if (ex instanceof RestClientException) {
			log.error("REST client failure on {} {} for broker={}", method, stripQuery(url), getBrokerName(), ex);
			return BrokerException.builder(
					ErrorCode.BROKER_UNAVAILABLE,
					"Broker communication failed for " + getBrokerName())
					.brokerCode(getBrokerName())
					.correlationId(correlationId)
					.cause(ex)
					.build();
		}

		log.error("Unexpected failure on {} {} for broker={}", method, stripQuery(url), getBrokerName(), ex);
		return BrokerException.builder(
				ErrorCode.INTERNAL_ERROR,
				"Unexpected error communicating with " + getBrokerName())
				.brokerCode(getBrokerName())
				.correlationId(correlationId)
				.cause(ex)
				.build();
	}

	private JsonNode parseJson(String rawResponse, String correlationId) {
		try {
			return objectMapper.readTree(rawResponse);
		} catch (Exception ex) {
			throw BrokerException.builder(
					ErrorCode.INTERNAL_ERROR,
					"Failed to parse JSON response from " + getBrokerName())
			.brokerCode(getBrokerName())
			.brokerRawMessage(rawResponse)
			.correlationId(correlationId)
			.cause(ex)
			.build();
		}
	}

	private void recordLatency(HttpMethod method, String url, long startNanos, boolean isBulkCall) {
		long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
		if (!isBulkCall && elapsedMs > SLOW_CALL_THRESHOLD_MS) {
			log.warn("Slow broker call: broker={}, {} {} took {} ms (threshold={} ms)",
					getBrokerName(), method, stripQuery(url), elapsedMs, SLOW_CALL_THRESHOLD_MS);
		} else {
			log.debug("Broker call: broker={}, {} {} took {} ms",
					getBrokerName(), method, stripQuery(url), elapsedMs);
		}
	}

	/**
	 * Fast query-string builder supporting both scalar values and repeated multi-value
	 * collections (e.g., ?i=NSE:RELIANCE&i=NSE:INFY for batch quotes).
	 */
	private static String appendQueryParams(String baseUrl, Map<String, ?> queryParams) {
		if (queryParams == null || queryParams.isEmpty()) {
			return baseUrl;
		}
		StringBuilder sb = new StringBuilder(baseUrl.length() + 48);
		sb.append(baseUrl);
		boolean hasQuery = baseUrl.indexOf('?') >= 0;
		for (var entry : queryParams.entrySet()) {
			String key = entry.getKey();
			Object val = entry.getValue();
			if (key == null || val == null) {
				continue;
			}
			if (val instanceof Collection<?> items) {
				for (Object item : items) {
					if (item != null) {
						sb.append(hasQuery ? '&' : '?');
						hasQuery = true;
						sb.append(encodeQuery(key)).append('=').append(encodeQuery(item.toString()));
					}
				}
			} else {
				sb.append(hasQuery ? '&' : '?');
				hasQuery = true;
				sb.append(encodeQuery(key)).append('=').append(encodeQuery(val.toString()));
			}
		}
		return sb.toString();
	}

	private static String encodeQuery(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

	private static boolean hasCause(Throwable throwable, Class<? extends Throwable> targetType) {
		Throwable current = throwable;
		while (current != null) {
			if (targetType.isInstance(current)) {
				return true;
			}
			current = current.getCause();
		}
		return false;
	}

	private static String stripQuery(String url) {
		int qIdx = url.indexOf('?');
		return (qIdx >= 0) ? url.substring(0, qIdx) : url;
	}
}