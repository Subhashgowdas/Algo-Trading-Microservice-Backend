package com.algotrade.brokerservice.service;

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
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.brokerservice.broker.BrokerLogin;
import com.algotrade.brokerservice.broker.BrokerLogins;
import com.algotrade.brokerservice.broker.BrokerSession;
import com.algotrade.brokerservice.cache.AccountSnapshot;
import com.algotrade.brokerservice.cache.BrokerAccountCache;
import com.algotrade.brokerservice.cache.CachedAccount;
import com.algotrade.brokerservice.dto.BrokerAccountView;
import com.algotrade.brokerservice.dto.BrokerLoginUrlResponse;
import com.algotrade.brokerservice.dto.BrokerSummary;
import com.algotrade.brokerservice.dto.CredentialField;
import com.algotrade.brokerservice.entity.BrokerAccount;
import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.model.BrokerCredentials;
import com.algotrade.brokerservice.repository.BrokerAccountRepository;
import com.algotrade.brokerservice.security.crypto.CredentialCipher;
import com.algotrade.brokerservice.security.crypto.CredentialCipher.Context;
import com.algotrade.brokerservice.session.BrokerSessionRules;
import com.algotrade.brokerservice.session.SessionEvents;
import com.algotrade.brokerservice.session.SessionProperties;
import com.algotrade.brokerservice.session.SessionState;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * A user's broker accounts, stored in this service's own database ({@code broker_accounts}): the
 * credentials and the daily broker session. Every method is scoped to one user id; secrets leave this
 * service only as {@link BrokerCredentials}, handed to a {@link BrokerLogin} or to order-service's
 * internal session API.
 * <p>
 * Secrets are encrypted with {@link CredentialCipher}, bound to (user, broker, purpose). Reads are
 * served by {@link BrokerAccountCache} (memory, then Redis) and reach the database only on a miss;
 * every change is written to the database first and then through to both cache levels. Read methods
 * are deliberately not {@code @Transactional}: a cache hit must not take a database connection.
 */
@Service
public class CredentialService {

	private static final Logger log = LoggerFactory.getLogger(CredentialService.class);

	private static final String SECRET_MASK = "********";
	private static final TypeReference<Map<String, String>> FIELD_MAP = new TypeReference<>() {};
	private static final int SWEEP_BATCH = 500;

	static final String API_KEY = "apiKey";
	static final String API_SECRET = "apiSecret";
	static final String AUTH_SECRET = "authSecret";

	private final BrokerAccountRepository accounts;
	private final BrokerCatalogService catalog;
	private final BrokerLogins logins;
	private final CredentialCipher cipher;
	private final ObjectMapper objectMapper;
	private final BrokerAccountCache cache;
	private final SessionEvents events;
	private final Duration expiringSoon;
	private final TransactionTemplate transactions;
	private final String redirectBaseUrl;
	private final Clock clock;

	@Autowired
	public CredentialService(BrokerAccountRepository accounts, BrokerCatalogService catalog,
			BrokerLogins logins, CredentialCipher cipher, ObjectMapper objectMapper,
			BrokerAccountCache cache, SessionEvents events, SessionProperties sessionProperties,
			TransactionTemplate transactions, @Value("${app.brokerOauth.redirect-base-url}") String redirectBaseUrl) {
		this(accounts, catalog, logins, cipher, objectMapper, cache, events, sessionProperties.expiringSoon(),
				transactions, redirectBaseUrl, Clock.systemUTC());
	}

	CredentialService(BrokerAccountRepository accounts, BrokerCatalogService catalog,
			BrokerLogins logins, CredentialCipher cipher, ObjectMapper objectMapper,
			BrokerAccountCache cache, SessionEvents events, Duration expiringSoon, TransactionTemplate transactions,
			String redirectBaseUrl, Clock clock) {
		if (redirectBaseUrl == null || redirectBaseUrl.isBlank()) {
			throw new IllegalArgumentException("app.brokerOauth.redirect-base-url must be set");
		}
		this.accounts = accounts;
		this.catalog = catalog;
		this.logins = logins;
		this.cipher = cipher;
		this.objectMapper = objectMapper;
		this.cache = cache;
		this.events = events;
		this.expiringSoon = expiringSoon;
		this.transactions = transactions;
		this.redirectBaseUrl = redirectBaseUrl.endsWith("/")
				? redirectBaseUrl.substring(0, redirectBaseUrl.length() - 1) : redirectBaseUrl;
		this.clock = clock;
	}

	// ------------------------------------------------------------------ accounts

	/**
	 * The user's accounts at the active brokers. Also the sign-in warm-up: the web app calls this
	 * right after sign-in, which puts every account into both cache levels with one database query.
	 */
	public List<BrokerAccountView> listAccounts(long userId) {
		List<BrokerSummary> brokers = catalog.listActiveBrokers();
		List<String> codes = brokers.stream().map(BrokerSummary::brokerCode).toList();
		Map<String, CachedAccount> found = cache.getAll(userId, codes, this::decode);
		if (found.size() < codes.size()) {
			found = loadAll(userId, codes);
		}
		Map<String, CachedAccount> byCode = found;
		return brokers.stream()
				.filter(broker -> byCode.containsKey(broker.brokerCode()) && !byCode.get(broker.brokerCode()).isAbsent())
				.map(broker -> toView(byCode.get(broker.brokerCode()), broker))
				.toList();
	}

	/** One query for all of a user's accounts; brokers without one get a "no account" entry. */
	private Map<String, CachedAccount> loadAll(long userId, List<String> codes) {
		Map<String, BrokerAccount> rows = new HashMap<>();
		accounts.findByUserIdOrderByBrokerCode(userId).forEach(row -> rows.put(row.getBrokerCode(), row));
		Map<String, CachedAccount> loaded = new LinkedHashMap<>();
		for (String code : codes) {
			BrokerAccount row = rows.get(code);
			CachedAccount account = row == null
					? CachedAccount.absent(AccountSnapshot.absent(userId, code, 0))
					: decode(AccountSnapshot.of(row));
			cache.loaded(account);
			loaded.put(code, account);
		}
		return loaded;
	}

	/** Validates the fields against the broker's credential form and replaces any stored ones. */
	@Transactional
	public BrokerAccountView saveCredentials(long userId, String brokerCode, Map<String, String> fields) {
		BrokerSummary broker = catalog.getActiveBroker(brokerCode);
		String code = broker.brokerCode();
		Map<String, String> values = validate(broker, fields);

		BrokerAccount account = accounts.findByUserIdAndBrokerCode(userId, code)
				.orElseGet(() -> new BrokerAccount(userId, code));
		boolean hadSession = account.hasLiveSession(clock.instant());
		account.setEncryptedCredentials(
				cipher.encrypt(toJson(values), new Context(userId, code, Context.CREDENTIALS)));
		// New credentials invalidate any session made with the old ones.
		account.clearSession();
		account = accounts.saveAndFlush(account);

		CachedAccount cached = decode(AccountSnapshot.of(account));
		cache.changed(cached);
		if (hadSession) {
			events.sessionEnded(userId, code);
		}
		log.info("Broker credentials saved: user={}, broker={}", userId, code);
		return toView(cached, broker);
	}

	/** Removes the account and its secrets. Does nothing if there is none. */
	@Transactional
	public void deleteAccount(long userId, String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		accounts.findByUserIdAndBrokerCode(userId, code).ifPresent(account -> {
			boolean hadSession = account.hasLiveSession(clock.instant());
			accounts.delete(account);
			cache.changed(CachedAccount.absent(
					AccountSnapshot.absent(userId, code, account.getId() == null ? 0 : account.getId())));
			if (hadSession) {
				events.sessionEnded(userId, code);
			}
			log.info("Broker account deleted: user={}, broker={}", userId, code);
		});
	}

	// ------------------------------------------------------------------ credentials

	public Optional<BrokerCredentials> findCredentials(long userId, String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		CachedAccount account = cache.get(userId, code, this::decode);
		if (account == null) {
			account = accounts.findByUserIdAndBrokerCode(userId, code)
					.map(row -> decode(AccountSnapshot.of(row)))
					.orElseGet(() -> CachedAccount.absent(AccountSnapshot.absent(userId, code, 0)));
			cache.loaded(account);
		}
		return account.isAbsent() ? Optional.empty() : Optional.of(account.credentials());
	}

	/**
	 * Credentials with a live broker session, for trading calls.
	 *
	 * @throws BrokerException AUTHENTICATION_FAILED (no account) or SESSION_EXPIRED (log in to the broker again)
	 */
	public BrokerCredentials getActiveCredentials(long userId, String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		BrokerCredentials credentials = findCredentials(userId, code).orElseThrow(() ->
				BrokerException.builder(ErrorCode.AUTHENTICATION_FAILED, "No broker credentials configured for " + code)
						.brokerCode(code).build());
		Long expiry = credentials.accessTokenExpiry();
		boolean live = credentials.accessToken() != null && expiry != null
				&& expiry > clock.millis() + SessionState.CLOCK_SKEW.toMillis();
		if (!live) {
			throw BrokerException.builder(ErrorCode.SESSION_EXPIRED,
					"Broker session expired or not started for " + code + ". Please log in to the broker again.")
					.brokerCode(code).build();
		}
		return credentials;
	}

	// ------------------------------------------------------------------ broker session

	/** The broker's login page; {@code state} must come back with the request token. */
	public BrokerLoginUrlResponse loginUrl(long userId, String brokerCode, String state) {
		BrokerCredentials credentials = requireCredentials(userId, brokerCode);
		return new BrokerLoginUrlResponse(logins.get(credentials.brokerName()).loginUrl(credentials, state),
				credentials.redirectUrl());
	}

	/**
	 * Exchanges the broker's one-time request token for a session and stores it.
	 * <p>
	 * Not transactional on purpose: the token exchange is a network call to the broker and must
	 * not hold a database connection. The store afterwards is a single save.
	 * <p>
	 * The stored expiry is the broker's real one ({@link BrokerSessionRules}), never later than what
	 * the broker reported.
	 */
	public BrokerAccountView connectSession(long userId, String brokerCode, String requestToken) {
		BrokerCredentials credentials = requireCredentials(userId, brokerCode);
		String code = credentials.brokerName();
		BrokerLogin login = logins.get(code);
		BrokerSession token = login.exchangeToken(credentials, requestToken);
		if (token == null || token.accessToken() == null || token.accessToken().isBlank()) {
			throw BrokerException.builder(ErrorCode.AUTHENTICATION_FAILED, "Broker did not return a session")
					.brokerCode(code).build();
		}

		Instant now = clock.instant();
		Instant expiresAt = BrokerSessionRules.expiresAt(login, now, token.expiresAt());
		BrokerAccount account = requireAccount(userId, code);
		account.startSession(cipher.encrypt(token.accessToken(), new Context(userId, code, Context.SESSION)),
				expiresAt, now);
		account = accounts.saveAndFlush(account);

		CachedAccount cached = decode(AccountSnapshot.of(account));
		cache.changed(cached);
		events.sessionStarted(userId, code, expiresAt);
		log.info("Broker session stored: user={}, broker={}, expires={}", userId, code, expiresAt);
		return toView(cached, catalog.getActiveBroker(code));
	}

	/** Forgets the broker session (after a broker logout or a rejected token). */
	@Transactional
	public void clearSession(long userId, String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		accounts.findByUserIdAndBrokerCode(userId, code).ifPresent(account -> {
			boolean hadSession = account.hasLiveSession(clock.instant());
			if (account.getEncryptedAccessToken() != null) {
				// Logged out early: the session ended now, not at its planned expiry.
				Instant end = account.getAccessTokenExpiresAt();
				account.setLastSessionExpiresAt(end != null && end.isBefore(clock.instant()) ? end : clock.instant());
			}
			account.clearSession();
			account = accounts.saveAndFlush(account);
			cache.changed(decode(AccountSnapshot.of(account)));
			if (hadSession) {
				events.sessionEnded(userId, code);
			}
		});
	}

	/**
	 * Drops ended session tokens from the database (the morning sweep). Each row is cleared only if
	 * unchanged since it was read, so a user logging in meanwhile is never undone.
	 *
	 * @return how many were removed
	 */
	public int sweepExpiredSessions() {
		int cleared = 0;
		List<BrokerAccount> batch;
		do {
			Instant now = clock.instant();
			batch = accounts.findExpiredSessions(now, Limit.of(SWEEP_BATCH));
			for (BrokerAccount row : batch) {
				Integer updated = transactions.execute(status ->
						accounts.clearExpiredSession(row.getId(), row.getVersion(), now));
				if (updated != null && updated > 0) {
					cleared++;
					accounts.findById(row.getId()).ifPresent(fresh -> cache.changed(decode(AccountSnapshot.of(fresh))));
				}
			}
		} while (batch.size() == SWEEP_BATCH);
		return cleared;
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

	/** Decrypts a stored row into its in-memory form. */
	private CachedAccount decode(AccountSnapshot snapshot) {
		if (snapshot.absent()) {
			return CachedAccount.absent(snapshot);
		}
		long userId = snapshot.userId();
		String code = snapshot.brokerCode();
		Map<String, String> fields = fromJson(
				cipher.decrypt(snapshot.encryptedCredentials(), new Context(userId, code, Context.CREDENTIALS)));

		String accessToken = null;
		Long expiry = null;
		if (snapshot.encryptedAccessToken() != null && snapshot.accessTokenExpiresAt() != null) {
			accessToken = cipher.decrypt(snapshot.encryptedAccessToken(), new Context(userId, code, Context.SESSION));
			expiry = snapshot.accessTokenExpiresAt().toEpochMilli();
		}

		Map<String, String> extras = new HashMap<>(fields);
		extras.keySet().removeAll(Set.of(API_KEY, API_SECRET, AUTH_SECRET));
		BrokerCredentials credentials = new BrokerCredentials(code, String.valueOf(userId), fields.get(API_KEY),
				fields.get(API_SECRET), fields.get(AUTH_SECRET), redirectUrl(code), accessToken, expiry, extras);
		return new CachedAccount(snapshot, fields, credentials);
	}

	private BrokerAccountView toView(CachedAccount account, BrokerSummary broker) {
		AccountSnapshot row = account.snapshot();
		SessionState state = SessionState.of(row.accessTokenExpiresAt(), row.connectedBefore(), clock.instant(),
				expiringSoon);
		return new BrokerAccountView(row.brokerCode(), broker.displayName(),
				mask(broker.credentialFields(), account.fields()), state.isLive(), state, row.sessionExpiresAt(),
				row.lastConnectedAt(), row.updatedAt());
	}

	private String toJson(Map<String, String> values) {
		return objectMapper.writeValueAsString(values);
	}

	private Map<String, String> fromJson(String json) {
		return objectMapper.readValue(json, FIELD_MAP);
	}
}
