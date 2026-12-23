package com.algotrade.broker_service.brokerAdapter.core;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.springframework.http.HttpMethod;

import com.algotrade.broker_service.dto.BrokerMetaDataConfig;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;

import tools.jackson.databind.JsonNode;

/**
 * Immutable, pre-compiled runtime representation of {@link BrokerMetaDataConfig}.
 *
 * Only what broker-service calls is compiled: the endpoints (method, pre-parsed URL template,
 * rate bucket, HOT vs BULK pool), the auth URL and the per-second rate limits. The document's
 * capabilities, dictionary and fieldRules are stored, and checked as JSON objects when the admin
 * saves them, but nothing here reads them.
 */
public final class CompiledBrokerConfig {

	private final BrokerMetaDataConfig source;
	private final String brokerCode;
	private final String authUrl;
	private final Map<String, EndpointSpec> endpoints;
	private final RateLimits rateLimits;

	private CompiledBrokerConfig(
			BrokerMetaDataConfig source,
			String brokerCode,
			String authUrl,
			Map<String, EndpointSpec> endpoints,
			RateLimits rateLimits) {
		this.source = source;
		this.brokerCode = brokerCode;
		this.authUrl = authUrl;
		this.endpoints = endpoints;
		this.rateLimits = rateLimits;
	}

	public static CompiledBrokerConfig compile(BrokerMetaDataConfig raw) {
		Objects.requireNonNull(raw, "BrokerMetaDataConfig must not be null");
		String cleanBaseUrl = stripTrailingSlash(raw.baseUrl());
		return new CompiledBrokerConfig(
				raw,
				raw.brokerCode(),
				stripTrailingSlash(raw.authUrl()),
				parseEndpoints(raw.endpoints(), cleanBaseUrl),
				parseRateLimits(raw.rateLimits()));
	}

	/**
	 * Reference-identity check used to detect if BrokerRegistryService refreshed metadata.
	 */
	public boolean isCompiledFrom(BrokerMetaDataConfig candidate) {
		return this.source == candidate;
	}

	public String brokerCode() {
		return brokerCode;
	}

	public String authUrl() {
		return authUrl;
	}

	public RateLimits rateLimits() {
		return rateLimits;
	}

	/**
	 * Resolves a configured endpoint by group and action (e.g., "orders", "place") in O(1).
	 */
	public EndpointSpec requireEndpoint(String group, String action) {
		String key = group + "." + action;
		EndpointSpec spec = endpoints.get(key);
		if (spec == null) {
			throw BrokerException.builder(
					ErrorCode.UNSUPPORTED_OPERATION,
					"Endpoint '" + key + "' is not configured for broker " + brokerCode)
			.brokerCode(brokerCode)
			.build();
		}
		return spec;
	}

	// ───────────────────────────────────────────────────────────────
	// Immutable Typed Sub-Models
	// ───────────────────────────────────────────────────────────────

	public enum RateLimitBucket {
		ORDER,
		QUOTE,
		HISTORICAL,
		GENERAL
	}

	/**
	 * Pre-parsed endpoint descriptor with zero-regex URL template expansion.
	 */
	public static final class EndpointSpec {
		private final String key;
		private final HttpMethod httpMethod;
		private final String staticFullUrl;
		private final List<String> staticSegments;
		private final List<String> paramNames;
		private final RateLimitBucket rateLimitBucket;
		private final boolean useBulkPool;

		private EndpointSpec(
				String key,
				HttpMethod httpMethod,
				String rawPath,
				String baseUrl,
				RateLimitBucket rateLimitBucket,
				boolean useBulkPool) {
			this.key = key;
			this.httpMethod = httpMethod;
			this.rateLimitBucket = rateLimitBucket;
			this.useBulkPool = useBulkPool;

			String fullTemplate = baseUrl + rawPath;
			if (fullTemplate.indexOf('{') < 0) {
				this.staticFullUrl = fullTemplate;
				this.staticSegments = List.of(fullTemplate);
				this.paramNames = Collections.emptyList();
			} else {
				this.staticFullUrl = null;
				List<String> segments = new ArrayList<>();
				List<String> params = new ArrayList<>();
				int cursor = 0;
				while (cursor < fullTemplate.length()) {
					int open = fullTemplate.indexOf('{', cursor);
					if (open < 0) {
						segments.add(fullTemplate.substring(cursor));
						break;
					}
					int close = fullTemplate.indexOf('}', open + 1);
					if (close < 0) {
						throw new IllegalArgumentException("Unclosed path variable in endpoint " + key + ": " + rawPath);
					}
					segments.add(fullTemplate.substring(cursor, open));
					params.add(fullTemplate.substring(open + 1, close).trim());
					cursor = close + 1;
				}
				if (segments.size() == params.size()) {
					segments.add("");
				}
				this.staticSegments = List.copyOf(segments);
				this.paramNames = List.copyOf(params);
			}
		}

		public HttpMethod httpMethod() {
			return httpMethod;
		}

		public RateLimitBucket rateLimitBucket() {
			return rateLimitBucket;
		}

		public boolean useBulkPool() {
			return useBulkPool;
		}

		/**
		 * Resolves the full URL with zero regex overhead. Static endpoints return
		 * the pre-built String with zero allocations.
		 */
		public String resolveUrl(Map<String, ?> pathVariables, String brokerCode) {
			if (staticFullUrl != null) {
				return staticFullUrl;
			}
			StringBuilder sb = new StringBuilder(staticSegments.get(0).length() + 32);
			for (int i = 0; i < paramNames.size(); i++) {
				sb.append(staticSegments.get(i));
				String paramName = paramNames.get(i);
				Object value = (pathVariables != null) ? pathVariables.get(paramName) : null;
				if (value == null || value.toString().isBlank()) {
					throw BrokerException.builder(
							ErrorCode.VALIDATION_ERROR,
							"Missing required path variable '{" + paramName + "}' for endpoint " + key)
					.brokerCode(brokerCode)
					.build();
				}
				sb.append(encodePathSegment(value.toString().trim()));
			}
			sb.append(staticSegments.get(paramNames.size()));
			return sb.toString();
		}

		private static String encodePathSegment(String value) {
			return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
		}
	}

	public record RateLimits(
			int ordersPerSecond,
			int quoteRequestsPerSecond,
			int historicalRequestsPerSecond,
			int generalRequestsPerSecond
			) {
		public int requestsPerSecondFor(RateLimitBucket bucket) {
			return switch (bucket) {
			case ORDER -> ordersPerSecond;
			case QUOTE -> quoteRequestsPerSecond;
			case HISTORICAL -> historicalRequestsPerSecond;
			case GENERAL -> generalRequestsPerSecond;
			};
		}
	}

	// ───────────────────────────────────────────────────────────────
	// One-Time Compilation Parsers
	// ───────────────────────────────────────────────────────────────

	private static Map<String, EndpointSpec> parseEndpoints(JsonNode root, String baseUrl) {
		Map<String, EndpointSpec> map = new HashMap<>();
		for (var groupEntry : root.properties()) {
			String group = groupEntry.getKey();
			JsonNode actionsNode = groupEntry.getValue();
			if (actionsNode != null && actionsNode.isObject()) {
				for (var actionEntry : actionsNode.properties()) {
					String action = actionEntry.getKey();
					JsonNode specNode = actionEntry.getValue();
					String methodStr = specNode.path("method").asString("GET").trim().toUpperCase(Locale.ROOT);
					String path = specNode.path("path").asString("").trim();
					if (!path.isBlank()) {
						String key = group + "." + action;
						HttpMethod httpMethod = HttpMethod.valueOf(methodStr);
						RateLimitBucket bucket = parseRateLimitBucket(specNode.path("rateBucket").asString("GENERAL"));
						boolean bulk = "BULK".equalsIgnoreCase(specNode.path("pool").asString("HOT").trim());
						map.put(key, new EndpointSpec(key, httpMethod, path, baseUrl, bucket, bulk));
					}
				}
			}
		}
		return Map.copyOf(map);
	}

	private static RateLimitBucket parseRateLimitBucket(String rawBucket) {
		if (rawBucket == null || rawBucket.isBlank()) {
			return RateLimitBucket.GENERAL;
		}
		try {
			return RateLimitBucket.valueOf(rawBucket.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException ex) {
			return RateLimitBucket.GENERAL;
		}
	}

	private static RateLimits parseRateLimits(JsonNode root) {
		return new RateLimits(
				Math.max(1, root.path("ordersPerSecond").asInt(10)),
				Math.max(1, root.path("quoteRequestsPerSecond").asInt(1)),
				Math.max(1, root.path("historicalRequestsPerSecond").asInt(3)),
				Math.max(1, root.path("generalRequestsPerSecond").asInt(10))
				);
	}

	private static String stripTrailingSlash(String url) {
		return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
	}
}