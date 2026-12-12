package com.algotrade.broker_service.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;

/** Broker login state: one use, same user, same broker. Redis is an in-memory map here. */
class BrokerLoginStateServiceTest {

	private final Map<String, String> redis = new HashMap<>();
	@SuppressWarnings("unchecked")
	private final ValueOperations<String, String> values = mock(ValueOperations.class);
	private final StringRedisTemplate template = mock(StringRedisTemplate.class);
	private BrokerLoginStateService states;

	@BeforeEach
	void setUp() {
		when(template.opsForValue()).thenReturn(values);
		org.mockito.Mockito.doAnswer(inv -> redis.put(inv.getArgument(0), inv.getArgument(1)))
				.when(values).set(anyString(), anyString(), eq(BrokerLoginStateService.TTL));
		when(template.execute(eq(BrokerLoginStateService.GET_AND_DELETE), org.mockito.ArgumentMatchers.<List<String>>any()))
				.thenAnswer(inv -> redis.remove(inv.<List<String>>getArgument(1).get(0)));
		states = new BrokerLoginStateService(template);
	}

	@Test
	void stateIsRandomUrlSafeAndStoredOnlyAsAHash() {
		String first = states.issue(7, "zerodha");
		String second = states.issue(7, "zerodha");

		assertThat(first).hasSize(32).matches("[A-Za-z0-9_-]+").isNotEqualTo(second);
		ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
		verify(values, org.mockito.Mockito.times(2)).set(key.capture(), eq("7:ZERODHA"), eq(BrokerLoginStateService.TTL));
		assertThat(key.getAllValues()).allSatisfy(k -> assertThat(k)
				.startsWith(BrokerLoginStateService.KEY_PREFIX).doesNotContain(first).doesNotContain(second));
	}

	@Test
	void stateWorksOnceForTheSameUserAndBroker() {
		String state = states.issue(7, "zerodha");

		states.consume(7, "ZERODHA", state);

		assertInvalid(() -> states.consume(7, "ZERODHA", state));
	}

	@Test
	void stateOfAnotherUserOrBrokerIsRejectedAndUsedUp() {
		String state = states.issue(7, "zerodha");

		assertInvalid(() -> states.consume(8, "zerodha", state));
		assertInvalid(() -> states.consume(7, "zerodha", state)); // consumed by the failed attempt
		String other = states.issue(7, "zerodha");
		assertInvalid(() -> states.consume(7, "fyers", other));
	}

	@Test
	void missingOrOversizedStateIsRejectedWithoutTouchingRedis() {
		assertInvalid(() -> states.consume(7, "zerodha", null));
		assertInvalid(() -> states.consume(7, "zerodha", " "));
		assertInvalid(() -> states.consume(7, "zerodha", "x".repeat(129)));
		verify(template, never()).execute(eq(BrokerLoginStateService.GET_AND_DELETE), org.mockito.ArgumentMatchers.<List<String>>any());
	}

	private static void assertInvalid(Runnable call) {
		assertThatThrownBy(call::run).isInstanceOfSatisfying(BrokerException.class,
				ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.BROKER_LOGIN_STATE_INVALID));
	}
}
