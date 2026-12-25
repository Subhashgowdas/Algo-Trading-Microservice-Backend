package com.algotrade.brokerservice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.brokerservice.broker.BrokerLogin;
import com.algotrade.brokerservice.broker.BrokerLogins;
import com.algotrade.brokerservice.broker.BrokerSession;
import com.algotrade.brokerservice.cache.BrokerAccountCache;
import com.algotrade.brokerservice.dto.BrokerAccountView;
import com.algotrade.brokerservice.dto.BrokerSummary;
import com.algotrade.brokerservice.dto.CredentialField;
import com.algotrade.brokerservice.entity.BrokerAccount;
import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.model.BrokerCredentials;
import com.algotrade.brokerservice.repository.BrokerAccountRepository;
import com.algotrade.brokerservice.security.crypto.AesGcmCredentialCipher;
import com.algotrade.brokerservice.security.crypto.CredentialCipherException;
import com.algotrade.brokerservice.security.crypto.CredentialEncryptionProperties;
import com.algotrade.brokerservice.session.SessionEvents;
import com.algotrade.brokerservice.session.SessionState;
import com.algotrade.brokerservice.zerodha.ZerodhaLogin;
import com.github.benmanes.caffeine.cache.Caffeine;

import tools.jackson.databind.json.JsonMapper;

class CredentialServiceTest {

	private static final long OWNER = 7;
	private static final long OTHER_USER = 8;
	private static final Instant NOW = Instant.parse("2026-12-06T04:00:00Z");
	private static final BrokerSummary ZERODHA = new BrokerSummary("ZERODHA", "Zerodha Kite Connect v3", List.of(
			new CredentialField("apiKey", "API key", false, true, 64),
			new CredentialField("apiSecret", "API secret", true, true, 128)));

	private final Map<String, BrokerAccount> table = new HashMap<>();
	private final BrokerAccountRepository repository = mock(BrokerAccountRepository.class);
	private final BrokerCatalogService catalog = mock(BrokerCatalogService.class);
	/** Zerodha's real session rule (06:00 IST); its calls are stubbed. */
	private static final BrokerLogin ZERODHA_RULE = new ZerodhaLogin(null, null, null);
	private final BrokerLogins logins = mock(BrokerLogins.class);
	private final BrokerLogin login = mock(BrokerLogin.class);
	private final SessionEvents events = mock(SessionEvents.class);
	private final MutableClock clock = new MutableClock(NOW);
	private final AtomicLong ids = new AtomicLong();
	private CredentialService service;

	/** A clock the test can move forward. */
	static final class MutableClock extends Clock {
		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void advance(Duration duration) {
			now = now.plus(duration);
		}

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}
	}

	@BeforeEach
	void setUp() {
		byte[] key = new byte[32];
		new SecureRandom().nextBytes(key);
		var cipher = new AesGcmCredentialCipher(
				new CredentialEncryptionProperties(1, Map.of("1", Base64.getEncoder().encodeToString(key))));

		when(repository.findByUserIdAndBrokerCode(anyLong(), anyString())).thenAnswer(inv ->
				Optional.ofNullable(table.get(inv.getArgument(0) + ":" + inv.getArgument(1))));
		when(repository.findByUserIdOrderByBrokerCode(anyLong())).thenAnswer(inv -> table.values().stream()
				.filter(a -> a.getUserId().equals(inv.getArgument(0))).toList());
		when(repository.saveAndFlush(any())).thenAnswer(inv -> {
			// as JPA would: an id on insert, +1 version on every write
			BrokerAccount account = inv.getArgument(0);
			if (account.getId() == null) {
				account.setId(ids.incrementAndGet());
			} else {
				account.setVersion(account.getVersion() + 1);
			}
			account.setUpdatedAt(clock.instant());
			table.put(account.getUserId() + ":" + account.getBrokerCode(), account);
			return account;
		});
		when(repository.save(any())).thenAnswer(inv -> repository.saveAndFlush(inv.getArgument(0)));

		when(catalog.getActiveBroker(anyString())).thenAnswer(inv -> {
			if (!"ZERODHA".equals(BrokerCatalogService.normalizeBrokerCode(inv.getArgument(0)))) {
				throw new BrokerException(ErrorCode.BROKER_NOT_FOUND, "Unknown broker");
			}
			return ZERODHA;
		});
		when(catalog.listActiveBrokers()).thenReturn(List.of(ZERODHA));
		when(logins.get(anyString())).thenReturn(login);
		when(login.code()).thenReturn("ZERODHA");
		when(login.sessionEndsAt(any())).thenAnswer(inv -> ZERODHA_RULE.sessionEndsAt(inv.getArgument(0)));

		var json = JsonMapper.builder().build();
		service = new CredentialService(repository, catalog, logins, cipher, json,
				BrokerAccountCache.localOnly(Caffeine.newBuilder().build(), json, clock), events,
				Duration.ofMinutes(10), new TransactionTemplate(mock(PlatformTransactionManager.class)),
				"http://localhost:3000/", clock);
	}

	@Test
	void savedCredentialsAreEncryptedAndOnlyMaskedHintsComeBack() {
		BrokerAccountView view = service.saveCredentials(OWNER, "zerodha",
				Map.of("apiKey", " test-key-abcd5678 ", "apiSecret", "very-secret-value"));

		assertThat(view.brokerCode()).isEqualTo("ZERODHA");
		assertThat(view.maskedFields()).containsExactlyInAnyOrderEntriesOf(
				Map.of("apiKey", "****5678", "apiSecret", "********"));
		assertThat(view.connected()).isFalse();

		BrokerAccount stored = table.get("7:ZERODHA");
		assertThat(stored.getEncryptedCredentials()).startsWith("k1.")
				.doesNotContain("very-secret-value").doesNotContain("test-key-abcd5678");
	}

	@Test
	void listedAccountsShowMasksComputedFromTheStoredCredentials() {
		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "test-key-abcd5678", "apiSecret", "very-secret-value"));

		assertThat(service.listAccounts(OWNER)).singleElement().satisfies(view -> {
			assertThat(view.displayName()).isEqualTo("Zerodha Kite Connect v3");
			assertThat(view.maskedFields()).containsExactlyInAnyOrderEntriesOf(
					Map.of("apiKey", "****5678", "apiSecret", "********"));
		});
	}

	@Test
	void fieldsUnknownToTheFormAreMaskedAsSecret() {
		assertThat(CredentialService.mask(List.of(), Map.of("apiKey", "test-key-abcd5678")))
				.containsExactly(Map.entry("apiKey", "********"));
	}

	@Test
	void credentialsDecryptForAdaptersWithTrimmedValuesAndRedirectUrl() {
		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", " key-1234 ", "apiSecret", "s3cr3t-value"));

		BrokerCredentials credentials = service.findCredentials(OWNER, "ZERODHA").orElseThrow();

		assertThat(credentials.apiKey()).isEqualTo("key-1234");
		assertThat(credentials.apiSecret()).isEqualTo("s3cr3t-value");
		assertThat(credentials.userId()).isEqualTo("7");
		assertThat(credentials.redirectUrl()).isEqualTo("http://localhost:3000/ZERODHA/callback");
		assertThat(credentials.toString()).doesNotContain("s3cr3t-value");
	}

	@Test
	void unknownMissingOrOversizedFieldsAreRejected() {
		assertThatThrownBy(() -> service.saveCredentials(OWNER, "ZERODHA",
				Map.of("apiKey", "k", "apiSecret", "s", "password", "p")))
				.isInstanceOf(BrokerException.class).hasMessageContaining("password");
		assertThatThrownBy(() -> service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "k")))
				.isInstanceOf(BrokerException.class).hasMessageContaining("API secret is required");
		assertThatThrownBy(() -> service.saveCredentials(OWNER, "ZERODHA",
				Map.of("apiKey", "k".repeat(65), "apiSecret", "s")))
				.isInstanceOf(BrokerException.class).hasMessageContaining("at most 64");
		assertThatThrownBy(() -> service.saveCredentials(OWNER, "ZERODHA",
				Map.of("apiKey", "k\nX", "apiSecret", "s")))
				.isInstanceOf(BrokerException.class).hasMessageContaining("invalid characters");
		assertThatThrownBy(() -> service.saveCredentials(OWNER, "NOPE", Map.of("apiKey", "k")))
				.isInstanceOf(BrokerException.class)
				.extracting(ex -> ((BrokerException) ex).getErrorCode()).isEqualTo(ErrorCode.BROKER_NOT_FOUND);
	}

	@Test
	void oneUserCannotSeeAnotherUsersAccount() {
		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-1234", "apiSecret", "secret"));

		assertThat(service.findCredentials(OTHER_USER, "ZERODHA")).isEmpty();
		assertThat(service.listAccounts(OTHER_USER)).isEmpty();
		assertThat(service.listAccounts(OWNER)).hasSize(1);
	}

	@Test
	void ciphertextCopiedIntoAnotherUsersRowDoesNotDecrypt() {
		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-1234", "apiSecret", "secret"));
		BrokerAccount stolen = new BrokerAccount(OTHER_USER, "ZERODHA");
		stolen.setEncryptedCredentials(table.get("7:ZERODHA").getEncryptedCredentials());
		table.put("8:ZERODHA", stolen);

		assertThatThrownBy(() -> service.findCredentials(OTHER_USER, "ZERODHA"))
				.isInstanceOf(CredentialCipherException.class);
	}

	@Test
	void decryptedCredentialsAreCachedAndEvictedOnChange() {
		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-1111", "apiSecret", "secret"));

		service.findCredentials(OWNER, "ZERODHA");
		service.findCredentials(OWNER, "ZERODHA");
		// only the save looked the row up: it wrote the new state through to the cache, so both reads hit it
		verify(repository, times(1)).findByUserIdAndBrokerCode(OWNER, "ZERODHA");

		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-2222", "apiSecret", "secret"));
		assertThat(service.findCredentials(OWNER, "ZERODHA").orElseThrow().apiKey()).isEqualTo("key-2222");
	}

	@Test
	void tradingNeedsALiveSession() {
		assertThatThrownBy(() -> service.getActiveCredentials(OWNER, "ZERODHA"))
				.isInstanceOf(BrokerException.class)
				.extracting(ex -> ((BrokerException) ex).getErrorCode()).isEqualTo(ErrorCode.AUTHENTICATION_FAILED);

		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-1234", "apiSecret", "secret"));
		assertThatThrownBy(() -> service.getActiveCredentials(OWNER, "ZERODHA"))
				.isInstanceOf(BrokerException.class)
				.extracting(ex -> ((BrokerException) ex).getErrorCode()).isEqualTo(ErrorCode.SESSION_EXPIRED);
	}

	@Test
	void brokerLoginStoresAnEncryptedSessionAndNewCredentialsEndIt() {
		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-1234", "apiSecret", "secret"));
		connect();

		assertThat(table.get("7:ZERODHA").getEncryptedAccessToken()).startsWith("k1.").doesNotContain("daily-access-token");
		assertThat(service.getActiveCredentials(OWNER, "ZERODHA").accessToken()).isEqualTo("daily-access-token");

		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-9999", "apiSecret", "secret"));
		assertThat(table.get("7:ZERODHA").getEncryptedAccessToken()).isNull();
		verify(events).sessionEnded(OWNER, "ZERODHA");
	}

	/** Saves credentials and logs in to Zerodha at NOW (09:30 IST); the broker claims a 48-hour token. */
	private BrokerAccountView connect() {
		if (!table.containsKey("7:ZERODHA")) {
			service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-1234", "apiSecret", "secret"));
		}
		when(login.exchangeToken(argThat(c -> "key-1234".equals(c.apiKey()) && "secret".equals(c.apiSecret())),
				eq("req-token"))).thenReturn(new BrokerSession("daily-access-token", NOW.plus(Duration.ofHours(48))));
		return service.connectSession(OWNER, "ZERODHA", "req-token");
	}

	@Test
	void sessionEndsAtTheBrokersRealResetNotWhenTheBrokerSays() {
		BrokerAccountView view = connect();

		Instant nextSixAmIst = Instant.parse("2026-12-07T00:30:00Z");
		assertThat(view.sessionState()).isEqualTo(SessionState.LIVE);
		assertThat(view.connected()).isTrue();
		assertThat(view.sessionExpiresAt()).isEqualTo(nextSixAmIst);
		assertThat(view.lastConnectedAt()).isEqualTo(NOW);
		verify(events).sessionStarted(OWNER, "ZERODHA", nextSixAmIst);
	}

	@Test
	void sessionStateFollowsTheClock() {
		assertThat(service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-1234", "apiSecret", "secret"))
				.sessionState()).isEqualTo(SessionState.NOT_CONNECTED);
		connect();

		clock.advance(Duration.ofHours(20).plusMinutes(25)); // 05:55 IST, 5 minutes left
		assertThat(service.listAccounts(OWNER)).singleElement()
				.satisfies(v -> assertThat(v.sessionState()).isEqualTo(SessionState.EXPIRING_SOON));

		clock.advance(Duration.ofMinutes(10)); // 06:05 IST
		assertThat(service.listAccounts(OWNER)).singleElement().satisfies(v -> {
			assertThat(v.sessionState()).isEqualTo(SessionState.EXPIRED);
			assertThat(v.connected()).isFalse();
			assertThat(v.sessionExpiresAt()).isEqualTo(Instant.parse("2026-12-07T00:30:00Z")); // kept for "expired at 6:00"
		});
		assertThatThrownBy(() -> service.getActiveCredentials(OWNER, "ZERODHA"))
				.extracting(ex -> ((BrokerException) ex).getErrorCode()).isEqualTo(ErrorCode.SESSION_EXPIRED);
	}

	@Test
	void loggingOutEndsTheSessionNowAndStaysAReconnect() {
		connect();
		clock.advance(Duration.ofHours(1));

		service.clearSession(OWNER, "ZERODHA");

		assertThat(service.listAccounts(OWNER)).singleElement().satisfies(v -> {
			assertThat(v.sessionState()).isEqualTo(SessionState.EXPIRED);
			assertThat(v.sessionExpiresAt()).isEqualTo(clock.instant());
		});
		verify(events).sessionEnded(OWNER, "ZERODHA");
	}

	@Test
	void accountListIsServedFromTheCacheAfterOneQuery() {
		service.listAccounts(OTHER_USER);
		service.listAccounts(OTHER_USER);
		service.findCredentials(OTHER_USER, "ZERODHA");

		// the first list cached "no Zerodha account" for this user; nothing after it reached the database
		verify(repository, times(1)).findByUserIdOrderByBrokerCode(OTHER_USER);
		verify(repository, times(0)).findByUserIdAndBrokerCode(OTHER_USER, "ZERODHA");
	}

	@Test
	void morningSweepClearsEndedSessionsAndRefreshesTheCache() {
		connect();
		clock.advance(Duration.ofHours(21)); // 06:30 IST next day
		BrokerAccount row = table.get("7:ZERODHA");
		when(repository.findExpiredSessions(any(), any())).thenReturn(List.of(row)).thenReturn(List.of());
		when(repository.clearExpiredSession(row.getId(), row.getVersion(), clock.instant())).thenAnswer(inv -> {
			row.setLastSessionExpiresAt(row.getAccessTokenExpiresAt());
			row.clearSession();
			row.setVersion(row.getVersion() + 1);
			return 1;
		});
		when(repository.findById(row.getId())).thenReturn(Optional.of(row));

		assertThat(service.sweepExpiredSessions()).isEqualTo(1);

		assertThat(service.findCredentials(OWNER, "ZERODHA").orElseThrow().accessToken()).isNull();
		assertThat(service.listAccounts(OWNER)).singleElement()
				.satisfies(v -> assertThat(v.sessionState()).isEqualTo(SessionState.EXPIRED));
	}

	@Test
	void loginUrlComesFromTheBrokersLogin() {
		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-1234", "apiSecret", "secret"));
		when(login.loginUrl(argThat(c -> "key-1234".equals(c.apiKey())
				&& "http://localhost:3000/ZERODHA/callback".equals(c.redirectUrl())), eq("state-1")))
				.thenReturn("https://kite.zerodha.com/connect/login?v=3&api_key=key-1234&redirect_params=state%3Dstate-1");

		assertThat(service.loginUrl(OWNER, "zerodha", "state-1").loginUrl())
				.contains("api_key=key-1234").contains("state%3Dstate-1");
	}

	@Test
	void deleteRemovesTheAccount() {
		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-1234", "apiSecret", "secret"));
		service.findCredentials(OWNER, "ZERODHA"); // now cached
		doAnswer(inv -> table.remove("7:ZERODHA")).when(repository).delete(any());

		service.deleteAccount(OWNER, "ZERODHA");

		assertThat(service.findCredentials(OWNER, "ZERODHA")).isEmpty();
	}
}
