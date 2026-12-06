package com.algotrade.authservice.service.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;

import com.algotrade.authservice.auth.config.AbuseProtectionProperties;
import com.algotrade.authservice.exception.TooManyRequestsException;

/** Auth review H1: login guessing limits. */
class AbuseProtectionServiceTest {

	private static final AbuseProtectionProperties LIMITS = new AbuseProtectionProperties(
			3, Duration.ofMinutes(5), 2, Duration.ofMinutes(15), 5, Duration.ofMinutes(30), 2, Duration.ofMinutes(15));

	private final InMemoryRateLimiter limiter = new InMemoryRateLimiter();
	private final AbuseProtectionService service = new AbuseProtectionService(limiter, LIMITS);

	@Test
	void accountLocksAfterTooManyFailuresWhateverTheEmailCase() {
		service.recordLoginFailure("owner@example.com");
		service.recordLoginFailure("OWNER@example.com ");

		assertThatThrownBy(() -> service.checkLoginAllowed("Owner@Example.com", "10.0.0.2"))
				.isInstanceOf(TooManyRequestsException.class)
				.satisfies(ex -> assertThat(((TooManyRequestsException) ex).getRetryAfter()).isPositive());
	}

	@Test
	void successfulLoginClearsFailures() {
		service.recordLoginFailure("owner@example.com");
		service.recordLoginSuccess("owner@example.com");
		service.recordLoginFailure("owner@example.com");

		assertThatCode(() -> service.checkLoginAllowed("owner@example.com", "10.0.0.2")).doesNotThrowAnyException();
	}

	@Test
	void oneIpIsLimitedAcrossAccounts() {
		service.checkLoginAllowed("a@example.com", "10.0.0.9");
		service.checkLoginAllowed("b@example.com", "10.0.0.9");
		service.checkLoginAllowed("c@example.com", "10.0.0.9");

		assertThatThrownBy(() -> service.checkLoginAllowed("d@example.com", "10.0.0.9"))
				.isInstanceOf(TooManyRequestsException.class);
		assertThatCode(() -> service.checkLoginAllowed("d@example.com", "10.0.0.10")).doesNotThrowAnyException();
	}

	@Test
	void codeEndpointsAreLimitedPerIp() {
		service.checkCodeEndpointAllowed("10.0.0.3");
		service.checkCodeEndpointAllowed("10.0.0.3");

		assertThatThrownBy(() -> service.checkCodeEndpointAllowed("10.0.0.3"))
				.isInstanceOf(TooManyRequestsException.class);
	}

	@Test
	void redisOutageDoesNotLockTheOwnerOut() {
		RateLimiter broken = mock(RateLimiter.class);
		when(broken.tryAcquire(anyString(), anyInt(), any())).thenThrow(new RedisConnectionFailureException("down"));
		when(broken.peek(anyString())).thenThrow(new RedisConnectionFailureException("down"));
		AbuseProtectionService failOpen = new AbuseProtectionService(broken, LIMITS);

		assertThatCode(() -> failOpen.checkLoginAllowed("owner@example.com", "10.0.0.2")).doesNotThrowAnyException();
		assertThatCode(() -> failOpen.recordLoginFailure("owner@example.com")).doesNotThrowAnyException();
	}
}
