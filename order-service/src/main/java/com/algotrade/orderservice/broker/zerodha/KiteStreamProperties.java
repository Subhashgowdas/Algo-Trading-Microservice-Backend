package com.algotrade.orderservice.broker.zerodha;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Kite's order stream, {@code app.brokers.zerodha.stream.*}. ({@code check-every}, in ms, is read
 * by the scheduler directly.)
 *
 * @param url       Kite's WebSocket
 * @param pollEvery the order book is read at least this often while orders are live, and always
 *                  right after a (re)connect
 */
@ConfigurationProperties("app.brokers.zerodha.stream")
public record KiteStreamProperties(
		@DefaultValue("wss://ws.kite.trade") URI url,
		@DefaultValue("30s") Duration pollEvery) {}
