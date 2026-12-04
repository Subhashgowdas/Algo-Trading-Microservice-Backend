package com.algotrade.broker_service.serviceImpl;

import java.net.SocketTimeoutException;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.algotrade.broker_service.brokerAdapter.BrokerAdapter;
import com.algotrade.broker_service.dto.BrokerCredentialResponse;
import com.algotrade.broker_service.dto.BrokerTokenResponse;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.factory.BrokerAdapterFactory;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.algotrade.broker_service.security.util.AesGcmEncryptionUtil;
import com.algotrade.broker_service.service.CredentialService;
import com.algotrade.common.cache.CacheService;
import com.github.benmanes.caffeine.cache.Cache;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Enterprise credential orchestration service with two-tier caching:
 *   Caffeine L1 (in-memory) -> AES-GCM encrypted Redis L2 -> auth-service (source of truth).
 *
 * Uses the isolated {@code internalRestClient} pool so external broker latency
 * can never starve internal credential lookups.
 */
@Service
public class CredentialServiceImpl implements CredentialService {

	private static final Logger log = LoggerFactory.getLogger(CredentialServiceImpl.class);

	private static final String CACHE_KEY_PREFIX = "brokerCreds:";
	private static final long REDIS_CACHE_TTL_SECONDS = 60 * 60;
	private static final long CLOCK_SKEW_BUFFER_MS = 30_000L;

	private final RestClient internalRestClient;
	private final String authServiceBaseUrl;
	private final String serviceToken;
	private final String redirectBaseUrl;
	private final byte[] encryptionKey;
	private final ObjectMapper objectMapper;
	private final CacheService redisCacheService;
	private final BrokerAdapterFactory brokerAdapterFactory;
	private final Cache<String, BrokerCredentials> brokerCredentialL1Cache;

	public CredentialServiceImpl(
			@Value("${app.internal.auth-service-base-url}") String authServiceBaseUrl,
			@Value("${app.internal.service-token}") String serviceToken,
			@Value("${app.encryption.secret-key}") String encryptionKeyBase64,
			@Value("${app.brokerOauth.redirect-base-url}") String redirectBaseUrl,
			BrokerAdapterFactory brokerAdapterFactory,
			@Qualifier("internalRestClient") RestClient internalRestClient,
			ObjectMapper objectMapper,
			CacheService redisCacheService,
			Cache<String, BrokerCredentials> brokerCredentialL1Cache) {

		this.authServiceBaseUrl = stripTrailingSlash(
				requireNonBlank(authServiceBaseUrl, "app.internal.auth-service-base-url"));
		this.serviceToken = requireNonBlank(serviceToken, "app.internal.service-token");
		this.redirectBaseUrl = stripTrailingSlash(
				requireNonBlank(redirectBaseUrl, "app.brokerOauth.redirect-base-url"));

		byte[] decodedKey = Base64.getDecoder().decode(
				requireNonBlank(encryptionKeyBase64, "app.encryption.secret-key"));
		if (decodedKey.length != 16 && decodedKey.length != 24 && decodedKey.length != 32) {
			throw new IllegalArgumentException(
					"AES-GCM encryption key must be 128, 192, or 256 bits (16, 24, or 32 bytes), got: "
							+ decodedKey.length + " bytes");
		}
		this.encryptionKey = decodedKey;

		this.brokerAdapterFactory = Objects.requireNonNull(brokerAdapterFactory, "brokerAdapterFactory must not be null");
		this.internalRestClient = Objects.requireNonNull(internalRestClient, "internalRestClient must not be null");
		this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
		this.redisCacheService = Objects.requireNonNull(redisCacheService, "redisCacheService must not be null");
		this.brokerCredentialL1Cache = Objects.requireNonNull(brokerCredentialL1Cache, "brokerCredentialL1Cache must not be null");
	}

	// ---------------------------------------------------------------
	// Public API
	// ---------------------------------------------------------------

	/**
	 * Fetch decrypted broker credentials for the specified user and broker.
	 * Returns null if the user has not configured credentials for this broker yet.
	 *
	 * Execution flow: Caffeine L1 -> Redis L2 -> auth-service fallback.
	 */
	@Override
	public BrokerCredentials getCredentials(String email, String brokerName) {
		String normalizedEmail = normalizeEmail(email);
		String normalizedBroker = normalizeBrokerName(brokerName);
		String cacheKey = buildCacheKey(normalizedEmail, normalizedBroker);

		// 1. L1 Caffeine cache lookup (sub-microsecond hot path)
		BrokerCredentials credentials = brokerCredentialL1Cache.getIfPresent(cacheKey);
		if (credentials != null) {
			log.debug("Credentials cache hit (L1) for broker={}", normalizedBroker);
			return credentials;
		}

		// 2. L2 Redis cache lookup (AES-GCM encrypted JSON payload)
		try {
			Optional<Object> rawRedis = redisCacheService.get(cacheKey);
			if (rawRedis.isPresent()) {
				if (rawRedis.get() instanceof String encryptedJsonPayload) {
					credentials = deserializeAndDecryptCredentials(encryptedJsonPayload);
					log.debug("Credentials cache hit (L2 Redis) for broker={}", normalizedBroker);
				} else {
					log.warn("Unexpected Redis payload type {} for broker={}; evicting stale key.",
							rawRedis.get().getClass().getSimpleName(), normalizedBroker);
					safeRedisDelete(cacheKey);
				}
			}
		} catch (Exception ex) {
			log.error("Redis credential read/decryption failed for broker={}; evicting key and falling back to auth-service.",
					normalizedBroker, ex);
			safeRedisDelete(cacheKey);
		}

		// 3. Downstream auth-service fetch (Source of Truth)
		if (credentials == null) {
			log.debug("Credentials cache miss (L1 & L2) for broker={}; querying auth-service.", normalizedBroker);
			credentials = fetchCredentialsFromAuthService(normalizedEmail, normalizedBroker);

			if (credentials != null) {
				try {
					String encryptedJsonPayload = serializeAndEncryptCredentials(credentials);
					redisCacheService.set(cacheKey, encryptedJsonPayload, REDIS_CACHE_TTL_SECONDS, TimeUnit.SECONDS);
				} catch (Exception ex) {
					log.error("Failed to write credentials to Redis L2 for broker={}.", normalizedBroker, ex);
				}
			}
		}

		// 4. Populate L1 cache
		if (credentials != null) {
			brokerCredentialL1Cache.put(cacheKey, credentials);
		}

		return credentials;
	}

	/**
	 * Hot-path helper for trading operations: fetches credentials and fails fast
	 * BEFORE any external broker call if credentials are missing or the daily
	 * OAuth access token has expired.
	 */
	public BrokerCredentials getActiveCredentials(String email, String brokerName) {
		String normalizedBroker = normalizeBrokerName(brokerName);
		BrokerCredentials credentials = getCredentials(email, normalizedBroker);

		if (credentials == null) {
			throw BrokerException.builder(
					ErrorCode.AUTHENTICATION_FAILED,
					"No broker credentials configured for " + normalizedBroker)
					.brokerCode(normalizedBroker)
					.build();
		}

		if (!credentials.hasValidAccessToken(CLOCK_SKEW_BUFFER_MS)) {
			throw BrokerException.builder(
					ErrorCode.SESSION_EXPIRED,
					"Daily broker session expired or not authenticated for " + normalizedBroker + ". Please re-login.")
					.brokerCode(normalizedBroker)
					.build();
		}

		return credentials;
	}

	/**
	 * Constructs the BrokerCredentialResponse by fetching the corresponding broker adapter
	 * to generate the OAuth authorization URL and report active session status.
	 */
	public BrokerCredentialResponse createCredentialResponse(BrokerCredentials credentials) {
		if (credentials == null) {
			return null;
		}

		BrokerAdapter adapter = brokerAdapterFactory.getAdapter(credentials.brokerName());
		String authUrl = adapter.getAuthorizationUrl(credentials.apiKey(), credentials.redirectUrl());
		boolean hasToken = credentials.hasValidAccessToken(CLOCK_SKEW_BUFFER_MS);

		return new BrokerCredentialResponse(hasToken, authUrl);
	}

	/**
	 * Persist broker credentials via auth-service and immediately invalidate both cache layers.
	 */
	@Override
	public void saveCredentials(String email, String brokerName, String apiKey, String apiSecret) {
		String normalizedEmail = normalizeEmail(email);
		String normalizedBroker = normalizeBrokerName(brokerName);

		if (apiKey == null || apiKey.isBlank()) {
			throw new BrokerException(ErrorCode.VALIDATION_ERROR, "API key must not be null or blank");
		}
		if (apiSecret == null || apiSecret.isBlank()) {
			throw new BrokerException(ErrorCode.VALIDATION_ERROR, "API secret must not be null or blank");
		}

		String redirectUrl = prepareOuthRedirectUrl(normalizedBroker);

		Map<String, String> requestBody = Map.of(
				"apiKey", encryptFieldValue(apiKey.trim()),
				"apiSecret", encryptFieldValue(apiSecret.trim()),
				"redirectUrl", encryptFieldValue(redirectUrl)
		);

		String endpointUrl = authServiceBaseUrl + "/api/internal/broker-credentials/" + normalizedBroker;
		executeAuthServiceRequest(endpointUrl, HttpMethod.POST, requestBody, normalizedEmail, Object.class);

		evictCredentialsCache(normalizedEmail, normalizedBroker);
		log.info("Saved credentials and evicted cache for user={}, broker={}",
				maskEmail(normalizedEmail), normalizedBroker);
	}

	/**
	 * Updates the daily OAuth access token while preserving existing API Key, Secret, and Redirect URL.
	 */
	@Override
	public void updateAccessToken(String email, String brokerName, BrokerTokenResponse accessToken) {
		String normalizedEmail = normalizeEmail(email);
		String normalizedBroker = normalizeBrokerName(brokerName);

		if (accessToken == null || accessToken.accessToken() == null || accessToken.accessToken().isBlank()) {
			throw new BrokerException(ErrorCode.VALIDATION_ERROR, "Access token must not be null or blank");
		}

		BrokerCredentials existingCredentials = getCredentials(normalizedEmail, normalizedBroker);
		if (existingCredentials == null) {
			throw BrokerException.builder(
					ErrorCode.NOT_FOUND,
					"Cannot update access token: no credentials configured for " + normalizedBroker)
					.brokerCode(normalizedBroker)
					.build();
		}

		Map<String, String> requestBody = Map.of(
				"apiKey", encryptFieldValue(existingCredentials.apiKey()),
				"apiSecret", encryptFieldValue(existingCredentials.apiSecret()),
				"redirectUrl", encryptFieldValue(
						existingCredentials.redirectUrl() != null ? existingCredentials.redirectUrl() : ""),
				"accessToken", encryptFieldValue(accessToken.accessToken()),
				"accessTokenExpiry", encryptFieldValue(String.valueOf(accessToken.expiryEpochMillis()))
		);

		String endpointUrl = authServiceBaseUrl + "/api/internal/broker-credentials/" + normalizedBroker;
		executeAuthServiceRequest(endpointUrl, HttpMethod.POST, requestBody, normalizedEmail, Object.class);

		evictCredentialsCache(normalizedEmail, normalizedBroker);
		log.info("Updated daily access token and evicted cache for user={}, broker={}",
				maskEmail(normalizedEmail), normalizedBroker);
	}

	/**
	 * Evict credentials from both local memory (L1) and distributed Redis (L2) caches.
	 */
	@Override
	public void evictCredentialsCache(String email, String brokerName) {
		String cacheKey = buildCacheKey(normalizeEmail(email), normalizeBrokerName(brokerName));
		brokerCredentialL1Cache.invalidate(cacheKey);
		safeRedisDelete(cacheKey);
	}

	@Override
	public String prepareOuthRedirectUrl(String brokerName) {
		return redirectBaseUrl + "/" + normalizeBrokerName(brokerName) + "/callback";
	}

	// ---------------------------------------------------------------
	// Private Helpers
	// ---------------------------------------------------------------

	private String buildCacheKey(String normalizedEmail, String normalizedBroker) {
		return CACHE_KEY_PREFIX + normalizedEmail + ":" + normalizedBroker;
	}

	private String normalizeEmail(String email) {
		if (email == null || email.isBlank()) {
			throw new BrokerException(ErrorCode.VALIDATION_ERROR, "User email must not be null or blank");
		}
		return email.trim().toLowerCase(Locale.ROOT);
	}

	private String normalizeBrokerName(String brokerName) {
		if (brokerName == null || brokerName.isBlank()) {
			throw new BrokerException(ErrorCode.BROKER_NOT_FOUND, "Broker name must not be null or blank");
		}
		return brokerName.trim().toUpperCase(Locale.ROOT);
	}

	@SuppressWarnings("unchecked")
	private BrokerCredentials fetchCredentialsFromAuthService(String normalizedEmail, String normalizedBroker) {
		String endpointUrl = authServiceBaseUrl + "/api/internal/broker-credentials/" + normalizedBroker;

		Map<String, Object> rawResponseBody =
				executeAuthServiceRequest(endpointUrl, HttpMethod.GET, null, normalizedEmail, Map.class);

		if (rawResponseBody == null || rawResponseBody.isEmpty() || rawResponseBody.get(normalizedBroker) == null) {
			return null;
		}

		Map<String, String> encryptedDataMap = objectMapper.convertValue(
				rawResponseBody.get(normalizedBroker),
				new TypeReference<Map<String, String>>() {}
		);

		if (encryptedDataMap == null || !encryptedDataMap.containsKey("apiKey") || encryptedDataMap.get("apiKey") == null) {
			throw BrokerException.builder(
					ErrorCode.INTERNAL_ERROR,
					"Invalid or missing API key payload from auth-service")
					.brokerCode(normalizedBroker)
					.build();
		}

		String accessToken = decryptOptionalField(encryptedDataMap.get("accessToken"));
		Long accessTokenExpiry = parseOptionalLong(decryptOptionalField(encryptedDataMap.get("accessTokenExpiry")));
		String redirectUrl = decryptFieldValue(encryptedDataMap.getOrDefault("redirectUrl", ""));
		String brokerClientId = decryptOptionalField(encryptedDataMap.get("brokerClientId"));
		Map<String, String> extras = (brokerClientId != null)
				? Map.of(BrokerCredentials.EXTRA_BROKER_CLIENT_ID, brokerClientId)
				: null;

		return new BrokerCredentials(
				normalizedBroker,
				normalizedEmail,
				decryptFieldValue(encryptedDataMap.get("apiKey")),
				decryptFieldValue(encryptedDataMap.get("apiSecret")),
				decryptOptionalField(encryptedDataMap.get("authSecret")),
				redirectUrl,
				accessToken,
				accessTokenExpiry,
				extras
		);
	}

	private <T> T executeAuthServiceRequest(
			String endpointUrl,
			HttpMethod httpMethod,
			Object requestBody,
			String userEmail,
			Class<T> responseType) {

		try {
			RestClient.RequestBodySpec spec = internalRestClient.method(httpMethod)
					.uri(endpointUrl)
					.header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken)
					.header("userEmail", userEmail)
					.contentType(MediaType.APPLICATION_JSON);

			if (requestBody != null) {
				spec = spec.body(requestBody);
			}

			return spec.retrieve().body(responseType);

		} catch (HttpClientErrorException e) {
			int status = e.getStatusCode().value();
			if (status == 404) {
				log.debug("Broker credentials not found at {}", endpointUrl);
				return null;
			}
			if (status == 401 || status == 403) {
				log.error("Internal auth-service rejected service token (HTTP {}) at {}", status, endpointUrl);
				throw BrokerException.builder(
						ErrorCode.INTERNAL_ERROR,
						"Internal auth-service authorization failed (HTTP " + status + ")")
						.httpStatusCode(status)
						.cause(e)
						.build();
			}
			log.error("Auth-service client error (HTTP {}) at {}", status, endpointUrl, e);
			throw BrokerException.builder(
					ErrorCode.INTERNAL_ERROR,
					"Auth-service returned client error (HTTP " + status + ")")
					.httpStatusCode(status)
					.cause(e)
					.build();

		} catch (HttpServerErrorException e) {
			int status = e.getStatusCode().value();
			log.error("Auth-service server error (HTTP {}) at {}", status, endpointUrl, e);
			throw BrokerException.builder(
					ErrorCode.BROKER_UNAVAILABLE,
					"Auth-service is temporarily unavailable (HTTP " + status + ")")
					.httpStatusCode(status)
					.cause(e)
					.build();

		} catch (ResourceAccessException e) {
			boolean isTimeout = e.getCause() instanceof SocketTimeoutException;
			ErrorCode code = isTimeout ? ErrorCode.NETWORK_TIMEOUT : ErrorCode.BROKER_UNAVAILABLE;
			log.error("Network failure calling auth-service at {}", endpointUrl, e);
			throw BrokerException.builder(code, "Auth-service is unreachable")
					.cause(e)
					.build();

		} catch (RestClientException e) {
			log.error("Unexpected REST client failure calling auth-service at {}", endpointUrl, e);
			throw BrokerException.builder(ErrorCode.INTERNAL_ERROR, "Auth-service communication failed")
					.cause(e)
					.build();
		}
	}

	private String encryptFieldValue(String plaintext) {
		try {
			return AesGcmEncryptionUtil.encrypt(plaintext, encryptionKey);
		} catch (Exception e) {
			throw new BrokerException(ErrorCode.INTERNAL_ERROR, "Credential field encryption failed", e);
		}
	}

	private String decryptFieldValue(String encrypted) {
		if (encrypted == null || encrypted.isBlank()) {
			return "";
		}
		try {
			return AesGcmEncryptionUtil.decrypt(encrypted, encryptionKey);
		} catch (Exception e) {
			throw new BrokerException(ErrorCode.INTERNAL_ERROR, "Credential field decryption failed", e);
		}
	}

	private String decryptOptionalField(String encrypted) {
		if (encrypted == null || encrypted.isBlank()) {
			return null;
		}
		String decrypted = decryptFieldValue(encrypted);
		return decrypted.isBlank() ? null : decrypted;
	}

	private Long parseOptionalLong(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return Long.parseLong(value.trim());
		} catch (NumberFormatException e) {
			throw new BrokerException(ErrorCode.INTERNAL_ERROR, "Invalid accessTokenExpiry format from auth-service", e);
		}
	}

	private String serializeAndEncryptCredentials(BrokerCredentials credentials) {
		try {
			String jsonPayload = objectMapper.writeValueAsString(credentials);
			return AesGcmEncryptionUtil.encrypt(jsonPayload, encryptionKey);
		} catch (Exception e) {
			throw new BrokerException(ErrorCode.INTERNAL_ERROR, "Serialization for L2 caching failed", e);
		}
	}

	private BrokerCredentials deserializeAndDecryptCredentials(String encryptedJsonPayload) {
		try {
			String decryptedJsonPayload = AesGcmEncryptionUtil.decrypt(encryptedJsonPayload, encryptionKey);
			return objectMapper.readValue(decryptedJsonPayload, BrokerCredentials.class);
		} catch (Exception e) {
			throw new BrokerException(ErrorCode.INTERNAL_ERROR, "Deserialization from L2 cache failed", e);
		}
	}

	private void safeRedisDelete(String cacheKey) {
		try {
			redisCacheService.delete(cacheKey);
		} catch (Exception ex) {
			log.warn("Failed to delete Redis cache key.", ex);
		}
	}

	private static String requireNonBlank(String value, String propertyName) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(propertyName + " must not be null or blank");
		}
		return value.trim();
	}

	private static String stripTrailingSlash(String url) {
		return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
	}

	private static String maskEmail(String email) {
		int atIdx = email.indexOf('@');
		if (atIdx <= 1) {
			return "***";
		}
		return email.charAt(0) + "***" + email.substring(atIdx);
	}
}