package com.algotrade.orderservice.paper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessionException;

/** Paper goes by the broker each trader is logged in to, not by the first one set. */
class PaperMarketTest {

	private static final long USER = 7;

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-28T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final Set<String> loggedIn = new HashSet<>();
	private boolean down;
	private PaperMarket market;

	@BeforeEach
	void setUp() {
		market = market(live("ZERODHA"), live("FYERS"));
	}

	@SuppressWarnings("unchecked")
	private PaperMarket market(Broker... brokers) {
		ObjectProvider<Broker> on = mock(ObjectProvider.class);
		when(on.orderedStream()).thenAnswer(c -> Stream.of(brokers));
		return new PaperMarket(on, new PaperProperties(BigDecimal.ONE, "ZERODHA,FYERS", null), clock);
	}

	private Broker live(String code) {
		return TestBrokers.live(code, TestBrokers.NO_PRICES).toBuilder().sessions(userId -> {
			if (down) {
				throw new BrokerSessionException("broker-service cannot be reached");
			}
			return loggedIn.contains(code) ? java.util.Optional.of(new BrokerSession("key", "token")) : java.util.Optional.empty();
		}).build();
	}

	@Test
	void theBrokerTheTraderIsLoggedInToComesFirst() {
		assertThat(market.codes(USER)).as("nobody logged in yet: the first set").containsExactly("ZERODHA", "FYERS");
		loggedIn.add("FYERS");
		assertThat(market.codes(USER)).containsExactly("FYERS", "ZERODHA");
		assertThat(market.codes(8)).as("each trader's own login").containsExactly("FYERS", "ZERODHA");
	}

	@Test
	void theLastOneStaysWhenTheLoginEndsOrCannotBeRead() {
		loggedIn.add("FYERS");
		market.codes(USER);
		loggedIn.clear();
		clock.advance(PaperMarket.LOGIN_FOR.plusSeconds(1));
		assertThat(market.codes(USER)).containsExactly("FYERS", "ZERODHA");
		down = true;
		assertThat(market.codes(USER)).containsExactly("FYERS", "ZERODHA");
		down = false;
		loggedIn.add("ZERODHA");
		assertThat(market.codes(USER)).containsExactly("ZERODHA", "FYERS");
	}

	@Test
	void onlyBrokersSwitchedOnHereCount() {
		assertThat(market(live("FYERS")).codes(USER)).containsExactly("FYERS");
		assertThat(market().codes(USER)).as("none on: as set").containsExactly("ZERODHA", "FYERS");
	}
}
