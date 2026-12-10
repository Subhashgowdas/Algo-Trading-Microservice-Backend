package com.algotrade.broker_service.serviceImpl;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.algotrade.broker_service.brokerAdapter.BrokerAdapter;
import com.algotrade.broker_service.dto.BrokerAccountView;
import com.algotrade.broker_service.dto.BrokerLoginUrlResponse;
import com.algotrade.broker_service.dto.BrokerSummary;
import com.algotrade.broker_service.dto.BrokerTokenResponse;
import com.algotrade.broker_service.dto.CredentialField;
import com.algotrade.broker_service.entity.BrokerAccount;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.factory.BrokerAdapterFactory;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.algotrade.broker_service.repository.BrokerAccountRepository;
import com.algotrade.broker_service.security.crypto.CredentialCipher;
import com.algotrade.broker_service.security.crypto.CredentialCipher.Context;
import com.algotrade.broker_service.service.BrokerCatalogService;
import com.algotrade.broker_service.service.CredentialService;
import com.github.benmanes.caffeine.cache.Cache;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Broker accounts stored in this service's own database ({@code broker_accounts}).
 * <p>
 * Secrets are encrypted with {@link CredentialCipher}, bound to (user, broker, purpose). Decrypted
 * credentials are kept in a short-lived in-memory cache for the trading hot path; it is evicted
 * after every committed change. With several instances, another instance may serve a stale entry
 * until its TTL ends ({@code app.credentials.cache-ttl}, default 5 minutes).
 */
@Service
public class CredentialServiceImpl implements CredentialService {

	private static final Logger log = LoggerFactory.getLogger(CredentialServiceImpl.class);

	private static final Duration CLOCK_SKEW = Duration.ofSeconds(30);
	private static final String SECRET_MASK = "********";
	private static final TypeReference<Map<String, String>> FIELD_MAP = new TypeReference<>() {};

	static final String API_KEY = "apiKey";
	static final String API_SECRET = "apiSecret";
	static final String AUTH_SECRET = "authSecret";

	private final BrokerAccountRepository accounts;
	private final BrokerCatalogService catalog;
	private final BrokerAdapterFactory adapters;
	private final CredentialCipher cipher;
	private final ObjectMapper objectMapper;
	private final Cache<String, BrokerCredentials> cache;
	private final String redirectBaseUrl;
	private final Clock clock;

	@Autowired
	public CredentialServiceImpl(BrokerAccountRepository accounts, BrokerCatalogService catalog,
			BrokerAdapterFactory adapters, CredentialCipher cipher, ObjectMapper objectMapper,
			Cache<String, BrokerCredentials> brokerCredentialL1Cache,
			@Value("${app.brokerOauth.redirect-base-url}") String redirectBaseUrl) {
		this(accounts, catalog, adapters, cipher, objectMapper, brokerCredentialL1Cache, redirectBaseUrl,
				Clock.systemUTC());
	}

	CredentialServiceImpl(BrokerAccountRepository accounts, BrokerCatalogService catalog,
			BrokerAdapterFactory adapters, CredentialCipher cipher, ObjectMapper objectMapper,
			Cache<String, BrokerCredentials> cache, String redirectBaseUrl, Clock clock) {
		if (redirectBaseUrl == null || redirectBaseUrl.isBlank()) {
			throw new IllegalArgumentException("app.brokerOauth.redirect-base-url must be set");
		}
		this.accounts = accounts;
		this.catalog = catalog;
		this.adapters = adapters;
		this.cipher = cipher;
		this.objectMapper = objectMapper;
		this.cache = cache;
		this.redirectBaseUrl = redirectBaseUrl.endsWith("/")
				? redirectBaseUrl.substring(0, redirectBaseUrl.length() - 1) : redirectBaseUrl;
		this.clock = clock;
	}

	// ------------------------------------------------------------------ accounts

	@Override
	@Transactional(readOnly = true)
	public List<BrokerAccountView> listAccounts(long userId) {
		Map<String, BrokerSummary> brokers = new HashMap<>();
		catalog.listActiveBrokers().forEach(b -> brokers.put(b.brokerCode(), b));
		return accounts.findByUserIdOrderByBrokerCode(userId).stream()
				.map(account -> toView(account, brokers.get(account.getBrokerCode()), decryptFields(account)))
				.toList();
	}

	@Override
	@Transactional
	public BrokerAccountView saveCredentials(long userId, String brokerCode, Map<String, String> fields) {
		BrokerSummary broker = catalog.getActiveBroker(brokerCode);
		String code = broker.brokerCode();
		Map<String, String> values = validate(broker, fields);

		BrokerAccount account = accounts.findByUserIdAndBrokerCode(userId, code)
				.orElseGet(() -> new BrokerAccount(userId, code));
		account.setEncryptedCredentials(
				cipher.encrypt(toJson(values), new Context(userId, code, Context.CREDENTIALS)));
		// New credentials invalidate any session made with the old ones.
		account.clearSession();
		account = accounts.saveAndFlush(account);

		evictAfterCommit(userId, code);
		log.info("Broker credentials saved: user={}, broker={}", userId, code);
		return toView(account, broker, values);
	}

	@Override
	@Transactional
	public void deleteAccount(long userId, String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		accounts.findByUserIdAndBrokerCode(userId, code).ifPresent(account -> {
			accounts.delete(account);
			log.info("Broker account deleted: user={}, broker={}", userId, code);
		});
		evictAfterCommit(userId, code);
	}

	// ------------------------------------------------------------------ credentials

	@Override
	@Transactional(readOnly = true)
	public Optional<BrokerCredentials> findCredentials(long userId, String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		String key = cacheKey(userId, code);
		BrokerCredentials cached = cache.getIfPresent(key);
		if (cached != null) {
			return Optional.of(cached);
		}
		Optional<BrokerCredentials> loaded = accounts.findByUserIdAndBrokerCode(userId, code).map(this::decrypt);
		loaded.ifPresent(credentials -> cache.put(key, credentials));
		return loaded;
	}

	@Override
	public BrokerCredentials getActiveCredentials(long userId, String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		BrokerCredentials credentials = findCredentials(userId, code).orElseThrow(() ->
				BrokerException.builder(ErrorCode.AUTHENTICATION_FAILED, "No broker credentials configured for " + code)
						.brokerCode(code).build());
		if (!credentials.hasValidAccessToken(CLOCK_SKEW.toMillis())) {
			throw BrokerException.builder(ErrorCode.SESSION_EXPIRED,
					"Broker session expired or not started for " + code + ". Please log in to the broker again.")
					.brokerCode(code).build();
		}
		return credentials;
	}

	// ------------------------------------------------------------------ broker session

	@Override
	public BrokerLoginUrlResponse loginUrl(long userId, String brokerCode, String state) {
		BrokerCredentials credentials = requireCredentials(userId, brokerCode);
		BrokerAdapter adapter = adapters.getAdapter(credentials.brokerName());
		return new BrokerLoginUrlResponse(
				adapter.getAuthorizationUrl(credentials.apiKey(), credentials.redirectUrl(), state),
				credentials.redirectUrl());
	}

	/**
	 * Not transactional on purpose: the token exchange is a network call to the broker and must
	 * not hold a database connection. The store afterwards is a single save.
	 */
	@Override
	public BrokerAccountView connectSession(long userId, String brokerCode, String requestToken) {
		BrokerCredentials credentials = requireCredentials(userId, brokerCode);
		String code = credentials.brokerName();
		BrokerTokenResponse token = adapters.getAdapter(code).exchangeRequestToken(
				requestToken, credentials.apiKey(), credentials.apiSecret(), credentials.redirectUrl());
		if (token == null || token.accessToken() == null || token.accessToken().isBlank()
				|| token.expiryEpochMillis() == null) {
			throw BrokerException.builder(ErrorCode.AUTHENTICATION_FAILED, "Broker did not return a session")
					.brokerCode(code).build();
		}

		BrokerAccount account = requireAccount(userId, code);
		account.setEncryptedAccessToken(
				cipher.encrypt(token.accessToken(), new Context(userId, code, Context.SESSION)));
		account.setAccessTokenExpiresAt(Instant.ofEpochMilli(token.expiryEpochMillis()));
		account = accounts.saveAndFlush(account);

		evictAfterCommit(userId, code);
		log.info("Broker session stored: user={}, broker={}, expires={}", userId, code,
				account.getAccessTokenExpiresAt());
		return toView(account, catalog.getActiveBroker(code), decryptFields(account));
	}

	@Override
	@Transactional
	public void clearSession(long userId, String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		accounts.findByUserIdAndBrokerCode(userId, code).ifPresent(account -> {
			account.clearSession();
			accounts.save(account);
		});
		evictAfterCommit(userId, code);
	}

	/** Where the broker returns after login: {@code <frontend>/<BROKER>/callback}. */
	String redirectUrl(String brokerCode) {
		return redirectBaseUrl + "/" + BrokerCatalogService.normalizeBrokerCode(brokerCode) + "/callback";
	}

	// ------------------------------------------------------------------ helpers

	private BrokerCredentials requireCredentials(long userId, String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		return findCredentials(userId, code).orElseThrow(() ->
				BrokerException.builder(ErrorCode.NOT_FOUND, "No credentials saved for " + code).brokerCode(code).build());
	}

	private BrokerAccount requireAccount(long userId, String code) {
		return accounts.findByUserIdAndBrokerCode(userId, code).orElseThrow(() ->
				BrokerException.builder(ErrorCode.NOT_FOUND, "No credentials saved for " + code).brokerCode(code).build());
	}

	/** Checks the submitted fields against the broker's form; returns trimmed values. */
	static Map<String, String> validate(BrokerSummary broker, Map<String, String> submitted) {
		Map<String, CredentialField> form = new LinkedHashMap<>();
		broker.credentialFields().forEach(f -> form.put(f.name(), f));

		Set<String> unknown = new TreeSet<>(submitted.keySet());
		unknown.removeAll(form.keySet());
		if (!unknown.isEmpty()) {
			throw new BrokerException(ErrorCode.VALIDATION_ERROR,
					"Unknown fields for " + broker.brokerCode() + ": " + String.join(", ", unknown));
		}

		Map<String, String> values = new LinkedHashMap<>();
		for (CredentialField field : form.values()) {
			String value = submitted.get(field.name());
			value = value == null ? "" : value.trim();
			if (value.isEmpty()) {
				if (field.required()) {
					throw new BrokerException(ErrorCode.VALIDATION_ERROR, field.label() + " is required");
				}
				continue;
			}
			if (value.length() > field.maxLength()) {
				throw new BrokerException(ErrorCode.VALIDATION_ERROR,
						field.label() + " must be at most " + field.maxLength() + " characters");
			}
			if (value.chars().anyMatch(Character::isISOControl)) {
				throw new BrokerException(ErrorCode.VALIDATION_ERROR, field.label() + " contains invalid characters");
			}
			values.put(field.name(), value);
		}
		return values;
	}

	/**
	 * Display hints: the last 4 characters of a non-secret value, a fixed mask for everything else.
	 * A field the form does not know (e.g. the broker was deactivated) is treated as secret.
	 */
	static Map<String, String> mask(List<CredentialField> form, Map<String, String> values) {
		Map<String, Boolean> secret = new HashMap<>();
		form.forEach(field -> secret.put(field.name(), field.secret()));
		Map<String, String> masked = new LinkedHashMap<>();
		values.forEach((name, value) -> masked.put(name,
				secret.getOrDefault(name, true) || value.length() <= 4
						? SECRET_MASK
						: "****" + value.substring(value.length() - 4)));
		return masked;
	}

	private BrokerCredentials decrypt(BrokerAccount account) {
		long userId = account.getUserId();
		String code = account.getBrokerCode();
		Map<String, String> fields = decryptFields(account);

		String accessToken = null;
		Long expiry = null;
		if (account.getEncryptedAccessToken() != null) {
			accessToken = cipher.decrypt(account.getEncryptedAccessToken(), new Context(userId, code, Context.SESSION));
			expiry = account.getAccessTokenExpiresAt().toEpochMilli();
		}

		Map<String, String> extras = new HashMap<>(fields);
		extras.keySet().removeAll(Set.of(API_KEY, API_SECRET, AUTH_SECRET));
		return new BrokerCredentials(code, String.valueOf(userId), fields.get(API_KEY), fields.get(API_SECRET),
				fields.get(AUTH_SECRET), redirectUrl(code), accessToken, expiry, extras);
	}

	private Map<String, String> decryptFields(BrokerAccount account) {
		return fromJson(cipher.decrypt(account.getEncryptedCredentials(),
				new Context(account.getUserId(), account.getBrokerCode(), Context.CREDENTIALS)));
	}

	/** @param broker the broker's catalog entry, or null when it is no longer active */
	private BrokerAccountView toView(BrokerAccount account, BrokerSummary broker, Map<String, String> fields) {
		Instant now = clock.instant();
		boolean connected = account.hasLiveSession(now.plus(CLOCK_SKEW));
		String displayName = broker == null ? account.getBrokerCode() : broker.displayName();
		List<CredentialField> form = broker == null ? List.of() : broker.credentialFields();
		return new BrokerAccountView(account.getBrokerCode(), displayName, mask(form, fields),
				connected, connected ? account.getAccessTokenExpiresAt() : null, account.getUpdatedAt());
	}

	/** Evicts once the transaction commits, so no reader can re-cache the old state. */
	private void evictAfterCommit(long userId, String code) {
		String key = cacheKey(userId, code);
		cache.invalidate(key);
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCompletion(int status) {
					cache.invalidate(key);
				}
			});
		}
	}

	private static String cacheKey(long userId, String code) {
		return userId + ":" + code;
	}

	private String toJson(Map<String, String> values) {
		return objectMapper.writeValueAsString(values);
	}

	private Map<String, String> fromJson(String json) {
		return objectMapper.readValue(json, FIELD_MAP);
	}
}
