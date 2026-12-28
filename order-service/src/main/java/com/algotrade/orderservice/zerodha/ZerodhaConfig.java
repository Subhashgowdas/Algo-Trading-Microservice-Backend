package com.algotrade.orderservice.zerodha;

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
import com.algotrade.orderservice.marketdata.MarketDataPrices;
import com.algotrade.orderservice.marketdata.MarketDataServiceProperties;
import com.algotrade.orderservice.trading.BrokerOrderRepository;
import com.algotrade.security.brokersession.BrokerServiceProperties;
import com.algotrade.security.brokersession.BrokerServiceSessions;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * Zerodha, only with {@code app.brokers.zerodha.enabled=true}: the broker, reached through the
 * execution gateway when {@code app.execution-gateway.urls} names one; its sessions from
 * broker-service (which needs INTERNAL_API_KEY, else the service does not start), its prices from
 * market-data-service, and the order stream. With it off, nothing here exists.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ ZerodhaProperties.class, BrokerServiceProperties.class, ExecutionGatewayProperties.class,
		KiteStreamProperties.class, MarketDataServiceProperties.class })
@ConditionalOnProperty(name = "app.brokers.zerodha.enabled", havingValue = "true")
public class ZerodhaConfig {

	/** For the order stream, and for calls to Kite while no execution gateway is set. */
	@Bean
	BrokerSessions zerodhaSessions(BrokerServiceProperties properties, Clock clock) {
		return new BrokerServiceSessions(ZerodhaBroker.CODE, properties, clock);
	}

	@Bean
	ZerodhaBroker zerodhaBroker(ZerodhaProperties properties, @Qualifier("zerodhaSessions") BrokerSessions sessions,
			ExecutionGatewayProperties gateway, MarketDataServiceProperties marketData, Clock clock) {
		return new ZerodhaBroker(properties,
				BrokerRoutes.of(ZerodhaBroker.CODE, properties.address(), sessions, new KiteAnswers(), gateway),
				MarketDataPrices.of(ZerodhaBroker.CODE, marketData, clock), clock);
	}

	@Bean
	Broker zerodha(ZerodhaBroker zerodhaBroker, @Qualifier("zerodhaSessions") BrokerSessions sessions) {
		return zerodhaBroker.broker().toBuilder().sessions(sessions).build();
	}

	@Bean
	BrokerOrderUpdates zerodhaOrderUpdates(ZerodhaBroker broker, @Qualifier("zerodhaSessions") BrokerSessions sessions,
			BrokerOrderRepository orders, ObjectProvider<OrderUpdates> listener, Clock clock, KiteStreamProperties stream) {
		return broker.updates(stream.url(), stream.pollEvery(), sessions,
				BrokerOrderUpdates.Wiring.of(ZerodhaBroker.CODE, orders, listener, clock));
	}
}
