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

	private static final String OWNER_IP = "10.0.0.2";
	private static final String ATTACKER_IP = "10.0.0.66";

	// 3 logins per IP; 2 failures per account and client; 4 per account overall; 2 code calls per IP
	private static final AbuseProtectionProperties LIMITS = new AbuseProtectionProperties(
			3, Duration.ofMinutes(5), 2, 4, Duration.ofMinutes(15), 5, Duration.ofMinutes(30), 2, Duration.ofMinutes(15));

	private final InMemoryRateLimiter limiter = new InMemoryRateLimiter();
	private final AbuseProtectionService service = new AbuseProtectionService(limiter, LIMITS);

	@Test
	void clientIsLockedForTheAccountAfterTooManyFailuresWhateverTheEmailCase() {
		service.recordLoginFailure("owner@example.com", ATTACKER_IP);
		service.recordLoginFailure("OWNER@example.com ", ATTACKER_IP);

		assertThatThrownBy(() -> service.checkLoginAllowed("Owner@Example.com", ATTACKER_IP))
				.isInstanceOf(TooManyRequestsException.class)
				.satisfies(ex -> assertThat(((TooManyRequestsException) ex).getRetryAfter()).isPositive());
	}

	@Test
	void aStrangerCannotLockTheOwnerOutFromAnotherClient() {
		service.recordLoginFailure("owner@example.com", ATTACKER_IP);
		service.recordLoginFailure("owner@example.com", ATTACKER_IP);

		assertThatCode(() -> service.checkLoginAllowed("owner@example.com", OWNER_IP)).doesNotThrowAnyException();
	}

	@Test
	void guessingSpreadOverManyClientsLocksTheAccount() {
		for (int i = 1; i <= 4; i++) {
			service.recordLoginFailure("owner@example.com", "10.0.1." + i);
		}

		assertThatThrownBy(() -> service.checkLoginAllowed("owner@example.com", OWNER_IP))
				.isInstanceOf(TooManyRequestsException.class);
	}

	@Test
	void successfulLoginClearsFailures() {
		service.recordLoginFailure("owner@example.com", OWNER_IP);
		service.recordLoginSuccess("owner@example.com", OWNER_IP);
		service.recordLoginFailure("owner@example.com", OWNER_IP);

		assertThatCode(() -> service.checkLoginAllowed("owner@example.com", OWNER_IP)).doesNotThrowAnyException();
	}

	@Test
	void ipv6LoopbackAndIpv4LoopbackShareCounters() {
		service.recordLoginFailure("owner@example.com", "127.0.0.1");
		service.recordLoginFailure("owner@example.com", "0:0:0:0:0:0:0:1");

		assertThatThrownBy(() -> service.checkLoginAllowed("owner@example.com", "::1"))
				.isInstanceOf(TooManyRequestsException.class);
	}

	@Test
	void keysHoldNeitherTheEmailNorColonsFromTheIp() {
		service.recordLoginFailure("owner@example.com", "2001:db8:1:2::5");

		String clientKey = AbuseProtectionService.clientFailureKey("owner@example.com", ClientIps.key("2001:db8:1:2::5"));
		assertThat(limiter.count(clientKey)).isEqualTo(1);
		assertThat(clientKey).doesNotContain("owner").doesNotContain("example.com")
				.endsWith(":v6-20010db800010002");
		assertThat(AbuseProtectionService.emailFailureKey("owner@example.com")).doesNotContain("@");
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

		assertThatCode(() -> failOpen.checkLoginAllowed("owner@example.com", OWNER_IP)).doesNotThrowAnyException();
		assertThatCode(() -> failOpen.recordLoginFailure("owner@example.com", OWNER_IP)).doesNotThrowAnyException();
	}

	@Test
	void attemptsLeftAreShownFromTheThirdFailureAndTheFifthLocks() {
		AbuseProtectionService deployed = new AbuseProtectionService(new InMemoryRateLimiter(),
				new AbuseProtectionProperties(20, Duration.ofMinutes(5), 5, 20, Duration.ofMinutes(15), 5,
						Duration.ofMinutes(15), 30, Duration.ofMinutes(15)));

		assertThat(deployed.recordLoginFailure("owner@example.com", OWNER_IP).attemptsLeft()).isNull();
		assertThat(deployed.recordLoginFailure("owner@example.com", OWNER_IP).attemptsLeft()).isNull();
		assertThat(deployed.recordLoginFailure("owner@example.com", OWNER_IP).attemptsLeft()).isEqualTo(2);
		assertThat(deployed.recordLoginFailure("owner@example.com", OWNER_IP).attemptsLeft()).isEqualTo(1);
		AbuseProtectionService.LoginFailure fifth = deployed.recordLoginFailure("owner@example.com", OWNER_IP);

		assertThat(fifth.locked()).isTrue();
		assertThat(fifth.lockedFor()).isEqualTo(Duration.ofMinutes(15));
		assertThatThrownBy(() -> deployed.checkLoginAllowed("owner@example.com", OWNER_IP))
				.isInstanceOf(com.algotrade.authservice.exception.AccountLockedException.class);
	}
}
