package com.algotrade.brokerservice.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.algotrade.brokerservice.broker.BrokerLogin;
import com.algotrade.brokerservice.broker.BrokerSession;
import com.algotrade.brokerservice.model.BrokerCredentials;
import com.algotrade.brokerservice.zerodha.ZerodhaLogin;

class BrokerSessionRulesTest {

	/** 09:30 IST on Sunday 6 Dec 2026. */
	private static final Instant MORNING = Instant.parse("2026-12-06T04:00:00Z");
	private static final BrokerLogin ZERODHA = new ZerodhaLogin(null, null, null);

	@Test
	void zerodhaEndsAtSixNextMorningIst() {
		assertThat(BrokerSessionRules.expiresAt(ZERODHA, MORNING, null)).isEqualTo(Instant.parse("2026-12-07T00:30:00Z"));
	}

	@Test
	void aLoginBeforeSixEndsTheSameMorning() {
		Instant fiveAmIst = Instant.parse("2026-12-05T23:30:00Z");
		assertThat(BrokerSessionRules.expiresAt(ZERODHA, fiveAmIst, null)).isEqualTo(Instant.parse("2026-12-06T00:30:00Z"));
	}

	@Test
	void aBrokerWithoutItsOwnRuleGetsAtMostADay() {
		BrokerLogin plain = new Plain(null);
		assertThat(BrokerSessionRules.expiresAt(plain, MORNING, null)).isEqualTo(MORNING.plus(Duration.ofHours(24)));
		assertThat(BrokerSessionRules.expiresAt(plain, MORNING, MORNING.plus(Duration.ofDays(30))))
				.isEqualTo(MORNING.plus(Duration.ofHours(24)));
	}

	@Test
	void aRuleBeyondADayIsCappedAndOneInThePastIsIgnored() {
		assertThat(BrokerSessionRules.expiresAt(new Plain(MORNING.plus(Duration.ofDays(3))), MORNING, null))
				.isEqualTo(MORNING.plus(Duration.ofHours(24)));
		assertThat(BrokerSessionRules.expiresAt(new Plain(MORNING.minusSeconds(1)), MORNING, null))
				.isEqualTo(MORNING.plus(Duration.ofHours(24)));
	}

	@Test
	void anEarlierExpiryFromTheBrokerWins() {
		Instant reported = MORNING.plus(Duration.ofHours(20));
		assertThat(BrokerSessionRules.expiresAt(new Plain(null), MORNING, reported)).isEqualTo(reported);
		assertThat(BrokerSessionRules.expiresAt(ZERODHA, MORNING, MORNING.minusSeconds(1)))
				.isEqualTo(Instant.parse("2026-12-07T00:30:00Z")); // nonsense from the broker is ignored
	}

	/** A broker login with an optional fixed rule; null keeps the default. */
	private record Plain(Instant rule) implements BrokerLogin {

		@Override
		public String code() {
			return "PLAIN";
		}

		@Override
		public String loginUrl(BrokerCredentials credentials, String state) {
			throw new UnsupportedOperationException();
		}

		@Override
		public BrokerSession exchangeToken(BrokerCredentials credentials, String requestToken) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void logout(BrokerCredentials credentials) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Instant sessionEndsAt(Instant issuedAt) {
			return rule == null ? BrokerLogin.super.sessionEndsAt(issuedAt) : rule;
		}
	}
}
