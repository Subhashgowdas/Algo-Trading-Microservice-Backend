package com.algotrade.broker_service.brokerAdapter.core;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.http.HttpMethod;

import com.algotrade.broker_service.dto.BrokerMetaDataConfig;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;

import tools.jackson.databind.JsonNode;

/**
 * Immutable, pre-compiled runtime representation of {@link BrokerMetaDataConfig}.
 *
 * 100% metadata-driven (zero hardcoded exchanges, endpoints, or GTT types):
 *  - Zero Jackson JsonNode tree traversal on the hot path
 *  - Zero regex / UriComponentsBuilder overhead via pre-parsed URL templates
 *  - Metadata-driven HttpMethod, RateLimitBucket, and HOT vs BULK pool routing
 *  - Pre-built O(1) bidirectional canonical <-> broker dictionary tables
 */
public final class CompiledBrokerConfig {

	private final BrokerMetaDataConfig source;
	private final String brokerCode;
	private final String baseUrl;
	private final String authUrl;
	private final Map<String, EndpointSpec> endpoints;
	private final Capabilities capabilities;
	private final DictionaryTable dictionary;
	private final FieldRules fieldRules;
	private final RateLimits rateLimits;

	private CompiledBrokerConfig(
			BrokerMetaDataConfig source,
			String brokerCode,
			String baseUrl,
			String authUrl,
			Map<String, EndpointSpec> endpoints,
			Capabilities capabilities,
			DictionaryTable dictionary,
			FieldRules fieldRules,
			RateLimits rateLimits) {
		this.source = source;
		this.brokerCode = brokerCode;
		this.baseUrl = baseUrl;
		this.authUrl = authUrl;
		this.endpoints = endpoints;
		this.capabilities = capabilities;
		this.dictionary = dictionary;
		this.fieldRules = fieldRules;
		this.rateLimits = rateLimits;
	}

	public static CompiledBrokerConfig compile(BrokerMetaDataConfig raw) {
		Objects.requireNonNull(raw, "BrokerMetaDataConfig must not be null");
		String cleanBaseUrl = stripTrailingSlash(raw.baseUrl());
		String cleanAuthUrl = stripTrailingSlash(raw.authUrl());
		return new CompiledBrokerConfig(
				raw,
				raw.brokerCode(),
				cleanBaseUrl,
				cleanAuthUrl,
				parseEndpoints(raw.endpoints(), cleanBaseUrl),
				parseCapabilities(raw.capabilities()),
				parseDictionary(raw.dictionary()),
				parseFieldRules(raw.fieldRules()),
				parseRateLimits(raw.rateLimits())
				);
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

	public String baseUrl() {
		return baseUrl;
	}

	public String authUrl() {
		return authUrl;
	}

	public Capabilities capabilities() {
		return capabilities;
	}

	public DictionaryTable dictionary() {
		return dictionary;
	}

	public FieldRules fieldRules() {
		return fieldRules;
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
		private final String rawPath;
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
			this.rawPath = rawPath;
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

		public String key() {
			return key;
		}

		public HttpMethod httpMethod() {
			return httpMethod;
		}

		public String rawPath() {
			return rawPath;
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

	public record IcebergCapability(int minLegs, int maxLegs, double minOrderValueEquity) {}

	public record MarketProtectionCapability(int autoValue, int minCustomValue, int maxCustomValue, double defaultPercentage) {}

	public record AutoSliceCapability(boolean supported, int maxSlices) {}

	public record MarketDataLimits(int maxQuoteInstruments, int maxOhlcInstruments, int maxLtpInstruments) {}

	public record Capabilities(
			IcebergCapability iceberg,
			MarketProtectionCapability marketProtection,
			AutoSliceCapability autoSlice,
			Set<String> mtfAllowedExchanges,
			MarketDataLimits marketDataLimits,
			boolean auctionSupport,
			boolean gttSupport,
			boolean amoSupport,
			boolean coSupport
			) {}

	public record OrderTypeRule(
			boolean requiresPrice,
			boolean requiresTriggerPrice,
			boolean supportsMarketProtection,
			boolean priceMustBeZero
			) {}

	public record VarietyRule(
			Set<String> requiredFields,
			Set<String> allowedProducts
			) {}

	public record ProductRule(
			Set<String> allowedSegments,
			Set<String> allowedTransactionTypes
			) {}

	public record ValidityRule(boolean requiresValidityTtl) {}

	public record GttTypeRule(int legCount) {}

	public record FieldRules(
			Map<String, OrderTypeRule> orderTypes,
			Map<String, VarietyRule> varieties,
			Map<String, ProductRule> products,
			Map<String, ValidityRule> validities,
			Map<String, GttTypeRule> gttTypes
			) {}

	public record RateLimits(
			int ordersPerSecond,
			int ordersPerMinute,
			int ordersPerDay,
			int maxModificationsPerOrder,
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

	/**
	 * O(1) bidirectional canonical <-> broker-native dictionary lookup table.
	 */
	public static final class DictionaryTable {
		private final Map<String, Map<String, String>> forward;
		private final Map<String, Map<String, String>> reverse;

		private DictionaryTable(
				Map<String, Map<String, String>> forward,
				Map<String, Map<String, String>> reverse) {
			this.forward = forward;
			this.reverse = reverse;
		}

		public String toBroker(String category, String canonicalValue, String brokerCode) {
			if (canonicalValue == null || canonicalValue.isBlank()) {
				throw BrokerException.builder(
						ErrorCode.VALIDATION_ERROR,
						"Missing canonical value for dictionary category '" + category + "'")
				.brokerCode(brokerCode)
				.build();
			}
			Map<String, String> table = forward.get(category);
			String mapped = (table != null) ? table.get(canonicalValue.trim().toUpperCase(Locale.ROOT)) : null;
			if (mapped == null) {
				ErrorCode code = "products".equals(category) ? ErrorCode.INVALID_PRODUCT : ErrorCode.VALIDATION_ERROR;
				throw BrokerException.builder(
						code,
						"Unsupported " + category + " value '" + canonicalValue + "' for broker " + brokerCode)
				.brokerCode(brokerCode)
				.build();
			}
			return mapped;
		}

		/**
		 * Optional lookup returning null if category or key is not configured.
		 */
		public String lookupOptional(String category, String canonicalValue) {
			if (canonicalValue == null || canonicalValue.isBlank()) {
				return null;
			}
			Map<String, String> table = forward.get(category);
			return (table != null) ? table.get(canonicalValue.trim().toUpperCase(Locale.ROOT)) : null;
		}

		/**
		 * Dynamic O(1) exchange-to-segment resolution backed by dictionary.exchangeSegments.
		 */
		public String exchangeSegment(String canonicalExchange) {
			String segment = lookupOptional("exchangeSegments", canonicalExchange);
			return (segment != null) ? segment.toUpperCase(Locale.ROOT) : null;
		}

		public String toCanonical(String category, String brokerValue) {
			if (brokerValue == null || brokerValue.isBlank()) {
				return null;
			}
			Map<String, String> table = reverse.get(category);
			if (table == null) {
				return brokerValue.trim().toUpperCase(Locale.ROOT);
			}
			String trimmed = brokerValue.trim();
			String mapped = table.get(trimmed);
			if (mapped != null) {
				return mapped;
			}
			mapped = table.get(trimmed.toUpperCase(Locale.ROOT));
			return (mapped != null) ? mapped : trimmed.toUpperCase(Locale.ROOT);
		}

		public boolean supportsCanonical(String category, String canonicalValue) {
			if (canonicalValue == null || canonicalValue.isBlank()) {
				return false;
			}
			Map<String, String> table = forward.get(category);
			return table != null && table.containsKey(canonicalValue.trim().toUpperCase(Locale.ROOT));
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

	private static Capabilities parseCapabilities(JsonNode root) {
		JsonNode icebergNode = root.path("iceberg");
		IcebergCapability iceberg = icebergNode.isObject()
				? new IcebergCapability(
						icebergNode.path("minLegs").asInt(2),
						icebergNode.path("maxLegs").asInt(50),
						icebergNode.path("minOrderValueEquity").asDouble(0.0))
						: null;

		JsonNode mpNode = root.path("marketProtection");
		MarketProtectionCapability mp = mpNode.isObject()
				? new MarketProtectionCapability(
						mpNode.path("autoValue").asInt(-1),
						mpNode.path("minCustomValue").asInt(1),
						mpNode.path("maxCustomValue").asInt(100),
						mpNode.path("defaultPercentage").asDouble(2.0))
						: null;

		JsonNode autoSliceNode = root.path("autoSlice");
		AutoSliceCapability autoSlice = autoSliceNode.isObject()
				? new AutoSliceCapability(
						autoSliceNode.path("supported").asBoolean(false),
						autoSliceNode.path("maxSlices").asInt(10))
						: new AutoSliceCapability(autoSliceNode.asBoolean(false), 10);

		Set<String> mtfExchanges = parseUpperStringSet(root.path("mtf").path("allowedExchanges"));

		JsonNode mdNode = root.path("marketDataLimits");
		MarketDataLimits mdLimits = new MarketDataLimits(
				mdNode.path("maxQuoteInstruments").asInt(500),
				mdNode.path("maxOhlcInstruments").asInt(1000),
				mdNode.path("maxLtpInstruments").asInt(1000));

		return new Capabilities(
				iceberg,
				mp,
				autoSlice,
				mtfExchanges,
				mdLimits,
				root.path("auctionSupport").asBoolean(false),
				root.path("gttSupport").asBoolean(false),
				root.path("amoSupport").asBoolean(false),
				root.path("coSupport").asBoolean(false)
				);
	}

	private static DictionaryTable parseDictionary(JsonNode root) {
		Map<String, Map<String, String>> forward = new HashMap<>();
		Map<String, Map<String, String>> reverse = new HashMap<>();

		for (var categoryEntry : root.properties()) {
			String category = categoryEntry.getKey();
			JsonNode entriesNode = categoryEntry.getValue();
			if (entriesNode != null && entriesNode.isObject()) {
				Map<String, String> fwd = new HashMap<>();
				Map<String, String> rev = new HashMap<>();
				for (var entry : entriesNode.properties()) {
					String canonical = entry.getKey().trim().toUpperCase(Locale.ROOT);
					String brokerVal = entry.getValue().asString("").trim();
					if (!brokerVal.isBlank()) {
						fwd.put(canonical, brokerVal);
						rev.putIfAbsent(brokerVal, canonical);
						rev.putIfAbsent(brokerVal.toUpperCase(Locale.ROOT), canonical);
					}
				}
				forward.put(category, Map.copyOf(fwd));
				reverse.put(category, Map.copyOf(rev));
			}
		}

		return new DictionaryTable(Map.copyOf(forward), Map.copyOf(reverse));
	}

	private static FieldRules parseFieldRules(JsonNode root) {
		Map<String, OrderTypeRule> orderTypes = new HashMap<>();
		JsonNode otNode = root.path("orderTypes");
		if (otNode.isObject()) {
			for (var entry : otNode.properties()) {
				JsonNode r = entry.getValue();
				boolean supportsMp = r.has("supportsMarketProtection")
						? r.path("supportsMarketProtection").asBoolean(false)
								: r.path("requiresMarketProtection").asBoolean(false);
				orderTypes.put(entry.getKey().trim().toUpperCase(Locale.ROOT), new OrderTypeRule(
						r.path("requiresPrice").asBoolean(false),
						r.path("requiresTriggerPrice").asBoolean(false),
						supportsMp,
						r.path("priceMustBeZero").asBoolean(false)));
			}
		}

		Map<String, VarietyRule> varieties = new HashMap<>();
		JsonNode vNode = root.path("varieties");
		if (vNode.isObject()) {
			for (var entry : vNode.properties()) {
				JsonNode r = entry.getValue();
				varieties.put(entry.getKey().trim().toUpperCase(Locale.ROOT), new VarietyRule(
						parseRawStringSet(r.path("requiredFields")),
						parseUpperStringSet(r.path("allowedProducts"))));
			}
		}

		Map<String, ProductRule> products = new HashMap<>();
		JsonNode pNode = root.path("products");
		if (pNode.isObject()) {
			for (var entry : pNode.properties()) {
				JsonNode r = entry.getValue();
				products.put(entry.getKey().trim().toUpperCase(Locale.ROOT), new ProductRule(
						parseUpperStringSet(r.path("allowedSegments")),
						parseUpperStringSet(r.path("allowedTransactionTypes"))));
			}
		}

		Map<String, ValidityRule> validities = new HashMap<>();
		JsonNode valNode = root.path("validities");
		if (valNode.isObject()) {
			for (var entry : valNode.properties()) {
				JsonNode r = entry.getValue();
				validities.put(entry.getKey().trim().toUpperCase(Locale.ROOT), new ValidityRule(
						r.path("requiresValidityTtl").asBoolean(false)));
			}
		}

		Map<String, GttTypeRule> gttTypes = new HashMap<>();
		JsonNode gttNode = root.path("gttTypes");
		if (gttNode.isObject()) {
			for (var entry : gttNode.properties()) {
				int legCount = entry.getValue().path("legCount").asInt(0);
				if (legCount > 0) {
					gttTypes.put(entry.getKey().trim().toUpperCase(Locale.ROOT), new GttTypeRule(legCount));
				}
			}
		}

		return new FieldRules(
				Map.copyOf(orderTypes),
				Map.copyOf(varieties),
				Map.copyOf(products),
				Map.copyOf(validities),
				Map.copyOf(gttTypes));
	}

	private static RateLimits parseRateLimits(JsonNode root) {
		return new RateLimits(
				Math.max(1, root.path("ordersPerSecond").asInt(10)),
				Math.max(1, root.path("ordersPerMinute").asInt(400)),
				Math.max(1, root.path("ordersPerDay").asInt(5000)),
				Math.max(1, root.path("maxModificationsPerOrder").asInt(25)),
				Math.max(1, root.path("quoteRequestsPerSecond").asInt(1)),
				Math.max(1, root.path("historicalRequestsPerSecond").asInt(3)),
				Math.max(1, root.path("generalRequestsPerSecond").asInt(10))
				);
	}

	private static Set<String> parseUpperStringSet(JsonNode arrayNode) {
		if (arrayNode == null || !arrayNode.isArray()) {
			return Collections.emptySet();
		}
		Set<String> result = new HashSet<>();
		for (JsonNode item : arrayNode) {
			String text = item.asString("").trim();
			if (!text.isBlank()) {
				result.add(text.toUpperCase(Locale.ROOT));
			}
		}
		return Set.copyOf(result);
	}

	private static Set<String> parseRawStringSet(JsonNode arrayNode) {
		if (arrayNode == null || !arrayNode.isArray()) {
			return Collections.emptySet();
		}
		Set<String> result = new HashSet<>();
		for (JsonNode item : arrayNode) {
			String text = item.asString("").trim();
			if (!text.isBlank()) {
				result.add(text);
			}
		}
		return Set.copyOf(result);
	}

	private static String stripTrailingSlash(String url) {
		return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
	}
}