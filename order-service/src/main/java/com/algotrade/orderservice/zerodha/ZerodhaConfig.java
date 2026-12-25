package com.algotrade.orderservice.zerodha;

import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.broker.port.OrderUpdates;
import com.algotrade.orderservice.marketdata.MarketDataPrices;
import com.algotrade.orderservice.marketdata.MarketDataServiceFeed;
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

	private static final Logger log = LoggerFactory.getLogger(ZerodhaConfig.class);

	/** For the order stream, and for calls to Kite while no execution gateway is set. */
	@Bean
	@ConditionalOnMissingBean(BrokerSessions.class)
	BrokerSessions zerodhaSessions(BrokerServiceProperties properties, Clock clock) {
		return new BrokerServiceSessions(ZerodhaBroker.CODE, properties, clock);
	}

	@Bean
	KiteRoute kiteRoute(ZerodhaProperties properties, BrokerSessions sessions, ExecutionGatewayProperties gateway) {
		log.info("Zerodha calls go {}", gateway.enabled() ? "through the execution gateway: " + gateway.urls()
				: "straight to " + properties.baseUrl() + " (no app.execution-gateway.urls)");
		return gateway.enabled() ? new GatewayKite(gateway, ZerodhaBroker.CODE) : new DirectKite(properties, sessions);
	}

	@Bean
	ZerodhaBroker zerodhaBroker(ZerodhaProperties properties, KiteRoute route, MarketDataServiceProperties marketData,
			Clock clock) {
		BrokerPrices prices = marketData.enabled() ? new MarketDataPrices(new MarketDataServiceFeed(marketData, clock), clock)
				: MarketDataPrices.off("Zerodha prices come from market-data-service, and app.market-data.url is not set.");
		return new ZerodhaBroker(properties, route, prices, clock);
	}

	@Bean
	Broker zerodha(ZerodhaBroker zerodha) {
		return zerodha.broker();
	}

	/** Updates are applied one at a time, in arrival order, off the socket's threads. */
	@Bean(destroyMethod = "shutdown")
	ExecutorService kiteUpdates() {
		return Executors.newSingleThreadExecutor(Thread.ofPlatform().name("kite-updates").daemon().factory());
	}

	@Bean
	ZerodhaOrderUpdates zerodhaOrderUpdates(ZerodhaBroker broker, BrokerSessions sessions, BrokerOrderRepository orders,
			ObjectProvider<OrderUpdates> listener, Clock clock, ExecutorService kiteUpdates, KiteStreamProperties stream) {
		return new ZerodhaOrderUpdates(broker, sessions, orders, listener, stream.url(), stream.pollEvery(), clock,
				ZerodhaOrderUpdates.jdkConnector(), kiteUpdates);
	}
}
