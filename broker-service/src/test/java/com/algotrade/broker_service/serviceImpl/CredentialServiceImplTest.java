package com.algotrade.broker_service.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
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
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.broker_service.brokerAdapter.BrokerAdapter;
import com.algotrade.broker_service.dto.BrokerAccountView;
import com.algotrade.broker_service.dto.BrokerSummary;
import com.algotrade.broker_service.dto.BrokerTokenResponse;
import com.algotrade.broker_service.dto.CredentialField;
import com.algotrade.broker_service.entity.BrokerAccount;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.factory.BrokerAdapterFactory;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.algotrade.broker_service.repository.BrokerAccountRepository;
import com.algotrade.broker_service.security.crypto.AesGcmCredentialCipher;
import com.algotrade.broker_service.security.crypto.CredentialCipherException;
import com.algotrade.broker_service.security.crypto.CredentialEncryptionProperties;
import com.algotrade.broker_service.service.BrokerCatalogService;
import com.github.benmanes.caffeine.cache.Caffeine;

import tools.jackson.databind.json.JsonMapper;

class CredentialServiceImplTest {

	private static final long OWNER = 7;
	private static final long OTHER_USER = 8;
	private static final Instant NOW = Instant.parse("2026-12-06T04:00:00Z");
	private static final BrokerSummary ZERODHA = new BrokerSummary("ZERODHA", "Zerodha Kite Connect v3", List.of(
			new CredentialField("apiKey", "API key", false, true, 64),
			new CredentialField("apiSecret", "API secret", true, true, 128)));

	private final Map<String, BrokerAccount> table = new HashMap<>();
	private final BrokerAccountRepository repository = mock(BrokerAccountRepository.class);
	private final BrokerCatalogService catalog = mock(BrokerCatalogService.class);
	private final BrokerAdapterFactory adapters = mock(BrokerAdapterFactory.class);
	private final BrokerAdapter adapter = mock(BrokerAdapter.class);
	private CredentialServiceImpl service;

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
			BrokerAccount account = inv.getArgument(0);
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
		when(adapters.getAdapter(anyString())).thenReturn(adapter);

		service = new CredentialServiceImpl(repository, catalog, adapters, cipher, JsonMapper.builder().build(),
				Caffeine.newBuilder().build(), "http://localhost:3000/", Clock.fixed(NOW, ZoneOffset.UTC));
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
		assertThat(CredentialServiceImpl.mask(List.of(), Map.of("apiKey", "test-key-abcd5678")))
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
		// one lookup by save, one by the first read; the second read is served from the cache
		verify(repository, times(2)).findByUserIdAndBrokerCode(OWNER, "ZERODHA");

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
		long expiry = System.currentTimeMillis() + Duration.ofHours(8).toMillis();
		when(adapter.exchangeRequestToken(eq("req-token"), eq("key-1234"), eq("secret"), anyString()))
				.thenReturn(new BrokerTokenResponse("daily-access-token", expiry));

		BrokerAccountView view = service.connectSession(OWNER, "ZERODHA", "req-token");

		assertThat(view.connected()).isTrue();
		assertThat(table.get("7:ZERODHA").getEncryptedAccessToken()).startsWith("k1.").doesNotContain("daily-access-token");
		assertThat(service.getActiveCredentials(OWNER, "ZERODHA").accessToken()).isEqualTo("daily-access-token");

		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-9999", "apiSecret", "secret"));
		assertThat(table.get("7:ZERODHA").getEncryptedAccessToken()).isNull();
	}

	@Test
	void loginUrlComesFromTheAdapter() {
		service.saveCredentials(OWNER, "ZERODHA", Map.of("apiKey", "key-1234", "apiSecret", "secret"));
		when(adapter.getAuthorizationUrl("key-1234", "http://localhost:3000/ZERODHA/callback", "state-1"))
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
