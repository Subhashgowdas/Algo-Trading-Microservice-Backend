package com.algotrade.orderservice.fyers;

import java.time.Clock;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.http.BrokerRoutes;
import com.algotrade.orderservice.broker.http.ExecutionGatewayProperties;
import com.algotrade.orderservice.broker.port.OrderUpdates;
import com.algotrade.orderservice.broker.updates.BrokerOrderUpdates;
import com.algotrade.orderservice.instruments.InstrumentCatalog;
import com.algotrade.orderservice.marketdata.MarketDataPrices;
import com.algotrade.orderservice.marketdata.MarketDataServiceProperties;
import com.algotrade.orderservice.trading.BrokerOrderRepository;
import com.algotrade.security.brokersession.BrokerServiceProperties;
import com.algotrade.security.brokersession.BrokerServiceSessions;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * Fyers, only with {@code app.brokers.fyers.enabled=true}: the broker, reached through the execution
 * gateway when {@code app.execution-gateway.urls} names one; its sessions from broker-service (which needs
 * INTERNAL_API_KEY, else the service does not start), its prices and instrument names from
 * market-data-service, and the order stream. With it off, nothing here exists.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ FyersProperties.class, BrokerServiceProperties.class, ExecutionGatewayProperties.class,
		MarketDataServiceProperties.class })
@ConditionalOnProperty(name = "app.brokers.fyers.enabled", havingValue = "true")
public class FyersConfig {

	/** For the order stream, and for calls to Fyers while no execution gateway is set. */
	@Bean
	BrokerSessions fyersSessions(BrokerServiceProperties properties, Clock clock) {
		return new BrokerServiceSessions(FyersBroker.CODE, properties, clock);
	}

	@Bean
	FyersBroker fyersBroker(FyersProperties properties, @Qualifier("fyersSessions") BrokerSessions sessions,
			ExecutionGatewayProperties gateway, MarketDataServiceProperties marketData, InstrumentCatalog catalog,
			Clock clock) {
		return new FyersBroker(properties,
				BrokerRoutes.of(FyersBroker.CODE, properties.address(), sessions, new FyersAnswers(), gateway),
				MarketDataPrices.of(FyersBroker.CODE, marketData, clock), catalog, clock);
	}

	@Bean
	Broker fyers(FyersBroker fyersBroker, @Qualifier("fyersSessions") BrokerSessions sessions) {
		return fyersBroker.broker().toBuilder().sessions(sessions).build();
	}

	@Bean
	BrokerOrderUpdates fyersOrderUpdates(FyersBroker broker, @Qualifier("fyersSessions") BrokerSessions sessions,
			BrokerOrderRepository orders, ObjectProvider<OrderUpdates> listener, Clock clock) {
		return broker.updates(sessions, BrokerOrderUpdates.Wiring.of(FyersBroker.CODE, orders, listener, clock));
	}
}
