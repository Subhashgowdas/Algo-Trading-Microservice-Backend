package com.algotrade.orderservice.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

import com.github.tomakehurst.wiremock.WireMockServer;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerContract;
import com.algotrade.orderservice.support.WireMocks;

/** Zerodha keeps the broker contract, against a simulated Kite with an empty order book. */
class ZerodhaBrokerContractTest extends BrokerContract {

	static WireMockServer kite;
	Broker broker;

	@BeforeAll
	static void start() {
		kite = new WireMockServer(wireMockConfig().dynamicPort());
		kite.start();
		WireMocks.warmUp(kite);
	}

	@AfterAll
	static void stop() {
		kite.stop();
	}

	@BeforeEach
	void reset() {
		kite.resetAll();
		kite.stubFor(get("/orders").willReturn(okJson("{\"status\":\"success\",\"data\":[]}")));
		broker = ZerodhaContractTest.broker(kite, () -> Optional.of(ZerodhaContractTest.SESSION)).broker();
	}

	@Override
	protected Broker broker() {
		return broker;
	}
}
