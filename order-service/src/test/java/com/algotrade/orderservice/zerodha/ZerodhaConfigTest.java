package com.algotrade.orderservice.zerodha;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.time.Clock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.algotrade.orderservice.broker.port.OrderUpdates;
import com.algotrade.orderservice.broker.updates.BrokerOrderUpdates;
import com.algotrade.orderservice.trading.BrokerOrderRepository;
import com.algotrade.security.brokersession.BrokerServiceSessions;
import com.algotrade.security.brokersession.BrokerSessions;

/** Zerodha switched on and off, as the service would start. */
class ZerodhaConfigTest {

	static final String KEY = "test-service-key-0123456789abcdefghijklmnop";

	ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(ZerodhaConfig.class)
			.withBean(Clock.class, Clock::systemUTC)
			.withBean(BrokerOrderRepository.class, () -> mock(BrokerOrderRepository.class))
			.withBean(OrderUpdates.class, () -> mock(OrderUpdates.class));

	@Test
	void offByDefault() {
		runner.run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).doesNotHaveBean(ZerodhaBroker.class);
			assertThat(context).doesNotHaveBean(BrokerOrderUpdates.class);
		});
	}

	@Test
	void onWithoutTheServiceKeyTheServiceDoesNotStart() {
		runner.withPropertyValues("app.brokers.zerodha.enabled=true").run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("INTERNAL_API_KEY");
		});
	}

	@Test
	void onWithTheKeyEverythingIsWired() {
		runner.withPropertyValues("app.brokers.zerodha.enabled=true", "app.broker-service.internal-api-key=" + KEY)
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).hasSingleBean(ZerodhaBroker.class);
					assertThat(context).hasSingleBean(BrokerOrderUpdates.class);
					assertThat(context.getBean(BrokerSessions.class)).isInstanceOf(BrokerServiceSessions.class);
					assertThat(context.getBean(ZerodhaProperties.class).product()).isEqualTo("CNC");
				});
	}
}
