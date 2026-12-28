package com.algotrade.orderservice.fyers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.time.Clock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.port.OrderUpdates;
import com.algotrade.orderservice.broker.updates.BrokerOrderUpdates;
import com.algotrade.orderservice.instruments.InstrumentCatalog;
import com.algotrade.orderservice.trading.BrokerOrderRepository;
import com.algotrade.orderservice.zerodha.ZerodhaConfig;
import com.algotrade.security.brokersession.BrokerSessions;

/** Fyers switched on and off, alone and next to Zerodha, as the service would start. */
class FyersConfigTest {

	static final String KEY = "app.broker-service.internal-api-key=test-service-key-0123456789abcdefghijklmnop";

	ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(FyersConfig.class, ZerodhaConfig.class)
			.withBean(Clock.class, Clock::systemUTC)
			.withBean(InstrumentCatalog.class, () -> mock(InstrumentCatalog.class))
			.withBean(BrokerOrderRepository.class, () -> mock(BrokerOrderRepository.class))
			.withBean(OrderUpdates.class, () -> mock(OrderUpdates.class));

	@Test
	void offByDefault() {
		runner.run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).doesNotHaveBean(Broker.class);
			assertThat(context).doesNotHaveBean(BrokerOrderUpdates.class);
		});
	}

	@Test
	void onWithoutTheServiceKeyTheServiceDoesNotStart() {
		runner.withPropertyValues("app.brokers.fyers.enabled=true").run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("INTERNAL_API_KEY");
		});
	}

	@Test
	void bothBrokersRunSideBySideEachWithItsOwnSessionsAndStream() {
		runner.withPropertyValues("app.brokers.fyers.enabled=true", "app.brokers.zerodha.enabled=true", KEY).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context.getBeansOfType(Broker.class).values()).extracting(Broker::code)
					.containsExactlyInAnyOrder("FYERS", "ZERODHA");
			assertThat(context.getBeansOfType(BrokerSessions.class)).hasSize(2);
			assertThat(context.getBeansOfType(BrokerOrderUpdates.class)).hasSize(2);
			assertThat(context.getBean(FyersProperties.class).product()).isEqualTo("CNC");
		});
	}
}
