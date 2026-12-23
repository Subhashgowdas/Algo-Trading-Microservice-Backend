package com.algotrade.orderservice.broker.zerodha;

import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.orderservice.broker.OrderUpdateListener;
import com.algotrade.orderservice.trading.BrokerOrderRepository;

/**
 * Zerodha, only with {@code app.brokers.zerodha.enabled=true}: the adapter, its sessions from
 * broker-service (which needs INTERNAL_API_KEY, else the service does not start), and the order
 * stream. With it off, nothing here exists.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ ZerodhaProperties.class, BrokerServiceProperties.class, KiteStreamProperties.class,
		MarketDataServiceProperties.class })
@ConditionalOnProperty(name = "app.brokers.zerodha.enabled", havingValue = "true")
public class ZerodhaConfig {

	@Bean
	@ConditionalOnMissingBean(KiteSessions.class)
	KiteSessions kiteSessions(BrokerServiceProperties properties, Clock clock) {
		return new BrokerServiceKiteSessions(properties, clock);
	}

	@Bean
	ZerodhaBroker zerodhaBroker(ZerodhaProperties properties, KiteSessions sessions) {
		return new ZerodhaBroker(properties, sessions);
	}

	@Bean
	ZerodhaInstruments zerodhaInstruments(ZerodhaProperties properties, KiteSessions sessions) {
		return new ZerodhaInstruments(properties, sessions);
	}

	@Bean
	ZerodhaData zerodhaData(ZerodhaProperties properties, KiteSessions sessions, Clock clock,
			MarketDataServiceProperties marketData, BrokerServiceProperties keys) {
		return new ZerodhaData(properties, sessions, clock,
				marketData.enabled() ? new MarketDataServiceFeed(marketData, keys, clock) : null);
	}

	/** Updates are applied one at a time, in arrival order, off the socket's threads. */
	@Bean(destroyMethod = "shutdown")
	ExecutorService kiteUpdates() {
		return Executors.newSingleThreadExecutor(Thread.ofPlatform().name("kite-updates").daemon().factory());
	}

	@Bean
	KiteOrderStream kiteOrderStream(ZerodhaBroker broker, KiteSessions sessions, BrokerOrderRepository orders,
			ObjectProvider<OrderUpdateListener> listener, Clock clock, ExecutorService kiteUpdates,
			KiteStreamProperties stream) {
		return new KiteOrderStream(broker, sessions, orders, listener, stream.url(), stream.pollEvery(), clock,
				KiteOrderStream.jdkConnector(), kiteUpdates);
	}
}
