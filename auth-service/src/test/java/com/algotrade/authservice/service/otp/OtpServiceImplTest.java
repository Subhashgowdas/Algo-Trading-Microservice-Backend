package com.algotrade.authservice.service.otp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.authservice.auth.config.AbuseProtectionProperties;
import com.algotrade.authservice.auth.config.OtpProperties;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.authservice.service.ratelimit.InMemoryRateLimiter;
import com.algotrade.authservice.util.EmailAddresses;
import com.algotrade.common.cache.CacheKeyPrefix;
import com.algotrade.common.cache.CacheService;
import com.algotrade.email.EmailSendException;
import com.algotrade.email.EmailSender;
import com.algotrade.email.RenderedEmail;
import com.algotrade.email.template.EmailTemplates;

/** Auth review C4 (code brute force), M5 (send limit) and L2 (hashed, constant-time codes). */
class OtpServiceImplTest {

	private static final String EMAIL = "Owner@Example.com";
	private static final String CODE = "123456";
	private static final String OWNER_KEY = EmailAddresses.fingerprint("owner@example.com");

	private final MapCache cache = new MapCache();
	private final InMemoryRateLimiter rateLimiter = new InMemoryRateLimiter();
	private final OtpGenerator generator = mock(OtpGenerator.class);
	private final EmailSender emailSender = mock(EmailSender.class);
	private OtpServiceImpl service;

	@BeforeEach
	void setUp() {
		when(generator.generate(anyInt())).thenReturn(CODE);
		EmailTemplates templates = mock(EmailTemplates.class);
		when(templates.render(anyString(), anyMap())).thenReturn(new RenderedEmail("s", "b", null));

		AbuseProtectionProperties limits = new AbuseProtectionProperties(20, Duration.ofMinutes(5), 5, 20,
				Duration.ofMinutes(15), 5, Duration.ofMinutes(30), 30, Duration.ofMinutes(15));
		service = new OtpServiceImpl(cache, generator, emailSender, rateLimiter,
				new OtpProperties(), limits, templates);
	}

	@Test
	void codeIsStoredHashedNotInPlainText() {
		service.sendOtp(EMAIL);

		Object stored = cache.get(CacheKeyPrefix.AUTH_OTP + OWNER_KEY).orElseThrow();
		assertThat(stored.toString()).hasSize(64).doesNotContain(CODE);
		assertThat(cache.keys()).noneMatch(key -> key.contains("example.com"));
	}

	@Test
	void undeliveredCodeIsDeletedAndTheRequestFails() {
		doThrow(new EmailSendException("SMTP send failed"))
				.when(emailSender).send(any());

		assertThatThrownBy(() -> service.sendOtp(EMAIL)).isInstanceOf(EmailSendException.class);

		assertThat(cache.get(CacheKeyPrefix.AUTH_OTP + OWNER_KEY)).as("no valid code the user never got").isEmpty();
		assertThat(service.verifyOtp(EMAIL, CODE)).isFalse();
	}

	@Test
	void correctCodeVerifiesOnceAndIgnoresEmailCase() {
		service.sendOtp(EMAIL);

		assertThat(service.verifyOtp("owner@example.com ", CODE)).isTrue();
		assertThat(service.verifyOtp(EMAIL, CODE)).as("one-time use").isFalse();
	}

	@Test
	void wrongCodeIsRejected() {
		service.sendOtp(EMAIL);

		assertThat(service.verifyOtp(EMAIL, "000000")).isFalse();
	}

	@Test
	void sixthAttemptIsBlockedAndTheCodeIsDestroyed() {
		service.sendResetToken(EMAIL);
		for (int i = 0; i < 5; i++) {
			assertThat(service.verifyResetToken(EMAIL, "00000" + i)).isFalse();
		}

		assertThatThrownBy(() -> service.verifyResetToken(EMAIL, CODE))
				.isInstanceOf(TooManyRequestsException.class);
		assertThat(cache.get(CacheKeyPrefix.AUTH_RESET_OTP + OWNER_KEY)).isEmpty();
	}

	@Test
	void requestingANewCodeDoesNotResetTheAttemptCount() {
		service.sendResetToken(EMAIL);
		for (int i = 0; i < 5; i++) {
			service.verifyResetToken(EMAIL, "00000" + i);
		}
		service.sendResetToken(EMAIL); // fresh code, same window

		assertThatThrownBy(() -> service.verifyResetToken(EMAIL, CODE))
				.isInstanceOf(TooManyRequestsException.class);
	}

	@Test
	void successResetsTheAttemptCount() {
		service.sendOtp(EMAIL);
		service.verifyOtp(EMAIL, "000000");
		service.verifyOtp(EMAIL, CODE);

		assertThat(rateLimiter.count("code-verify:reg:" + OWNER_KEY)).isZero();
	}

	@Test
	void sendingIsLimitedPerEmail() {
		for (int i = 0; i < 4; i++) {
			service.sendOtp(EMAIL);
		}
		service.sendOtp("owner@EXAMPLE.com"); // the fifth: same email in another case

		assertThatThrownBy(() -> service.sendOtp(EMAIL)).isInstanceOf(TooManyRequestsException.class);
	}

	@Test
	void anAccountExistsNoticeCountsLikeACodeAndCarriesNone() {
		for (int i = 0; i < 5; i++) {
			service.sendAccountExistsNotice(EMAIL);
		}

		assertThat(cache.get(CacheKeyPrefix.AUTH_OTP + OWNER_KEY)).as("no code to guess").isEmpty();
		assertThatThrownBy(() -> service.sendOtp(EMAIL)).isInstanceOf(TooManyRequestsException.class);
	}

	@Test
	void throttlingAResetForAnUnknownEmailSendsNothing() {
		service.throttleResetSend(EMAIL);

		org.mockito.Mockito.verifyNoInteractions(emailSender);
		assertThat(rateLimiter.count("code-send:reset:" + OWNER_KEY)).isEqualTo(1);
	}

	/** CacheService backed by a map; TTLs are ignored. */
	private static final class MapCache implements CacheService {
		private final Map<String, Object> values = new HashMap<>();

		@Override public void set(String key, Object value, long ttl, TimeUnit unit) { values.put(key, value); }
		@Override public Optional<Object> get(String key) { return Optional.ofNullable(values.get(key)); }
		@Override public void delete(String key) { values.remove(key); }
		@Override public boolean exists(String key) { return values.containsKey(key); }
		java.util.Set<String> keys() { return values.keySet(); }
	}
}
