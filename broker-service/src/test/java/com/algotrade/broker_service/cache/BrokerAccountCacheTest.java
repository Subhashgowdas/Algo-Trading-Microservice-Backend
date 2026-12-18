package com.algotrade.broker_service.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.github.benmanes.caffeine.cache.Caffeine;

import tools.jackson.databind.json.JsonMapper;

class BrokerAccountCacheTest {

	private static final Instant NOW = Instant.parse("2026-12-07T04:00:00Z");

	private final BrokerAccountCache cache = BrokerAccountCache.localOnly(Caffeine.newBuilder().build(),
			JsonMapper.builder().build(), Clock.fixed(NOW, ZoneOffset.UTC));

	@Test
	void aSlowReaderCannotPutBackAnOlderVersion() {
		cache.changed(account(1, 5));
		cache.loaded(account(1, 4)); // read from the database before the change committed

		assertThat(cache.get(7, "ZERODHA", s -> null).snapshot().version()).isEqualTo(5);
	}

	@Test
	void aDeletedRowStaysDeletedButANewRowWins() {
		cache.changed(CachedAccount.absent(AccountSnapshot.absent(7, "ZERODHA", 1)));
		cache.loaded(account(1, 9));
		assertThat(cache.get(7, "ZERODHA", s -> null).isAbsent()).isTrue();

		cache.loaded(account(2, 0)); // the user added the broker again
		assertThat(cache.get(7, "ZERODHA", s -> null).snapshot().id()).isEqualTo(2);
	}

	@Test
	void aStaleNoAccountReadCannotHideARealAccount() {
		cache.changed(account(3, 0));
		cache.loaded(CachedAccount.absent(AccountSnapshot.absent(7, "ZERODHA", 0)));

		assertThat(cache.get(7, "ZERODHA", s -> null).isAbsent()).isFalse();
	}

	@Test
	void redisCopyExpiresWhenTheSessionEnds() {
		Instant sessionEnd = NOW.plus(Duration.ofHours(3));
		AccountSnapshot live = snapshot(1, 1, sessionEnd);

		assertThat(cache.redisExpiry(live, NOW)).isEqualTo(sessionEnd.minusSeconds(30));
		assertThat(cache.redisExpiry(snapshot(1, 1, null), NOW)).isEqualTo(NOW.plus(Duration.ofHours(24)));
		assertThat(cache.redisExpiry(AccountSnapshot.absent(7, "ZERODHA", 0), NOW)).isEqualTo(NOW.plusSeconds(60));
	}

	@Test
	void secretsNeverAppearInToString() {
		AccountSnapshot snapshot = new AccountSnapshot(1, 7, "ZERODHA", false, "k1.cipher-of-credentials",
				"k1.cipher-of-token", null, null, null, NOW, 1);
		assertThat(snapshot.toString()).doesNotContain("cipher-of");
	}

	private static CachedAccount account(long id, long version) {
		return new CachedAccount(snapshot(id, version, null), java.util.Map.of(), null);
	}

	private static AccountSnapshot snapshot(long id, long version, Instant sessionEnd) {
		return new AccountSnapshot(id, 7, "ZERODHA", false, "enc", sessionEnd == null ? null : "tok", sessionEnd,
				null, null, NOW, version);
	}
}
