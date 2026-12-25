package com.algotrade.brokerservice.cache;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** A Redis outage at start-up never stops the service; the listener connects once Redis is back. */
class CacheInvalidationListenerTest {

	final RedisMessageListenerContainer container = mock(RedisMessageListenerContainer.class);
	final CacheInvalidationListener listener = new CacheInvalidationListener(container);

	@Test
	void redisDownIsRetriedUntilItIsBackAndThenLeftAlone() {
		doThrow(new RedisConnectionFailureException("refused")).doNothing().when(container).start();

		assertThatCode(listener::connect).doesNotThrowAnyException();
		listener.connect();
		listener.connect();

		var order = inOrder(container);
		order.verify(container).start();
		order.verify(container).stop(); // reset, or the second start would do nothing
		order.verify(container).start();
		verify(container, times(2)).start();
	}

	@Test
	void redisUpConnectsOnce() {
		doNothing().when(container).start();

		listener.connect();
		listener.connect();

		verify(container, times(1)).start();
	}
}
