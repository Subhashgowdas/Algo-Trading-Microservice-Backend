package com.algotrade.orderservice.zerodha;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.security.brokersession.BrokerSession;

/** Kite's WebSocket: its address, and what its messages say. */
class KiteOrderSocketTest {

	KiteOrderSocket socket = new KiteOrderSocket(URI.create("wss://ws.kite.test"));

	@Test
	void theSessionGoesInTheAddress() {
		assertThat(socket.address(new BrokerSession("key", "to/ken")).uri())
				.isEqualTo(URI.create("wss://ws.kite.test?api_key=key&access_token=to%2Fken"));
	}

	@Test
	void anOrderMessageIsAnOrderOfTheOrderBook() {
		BrokerOrderReport report = socket.read("{\"type\":\"order\",\"id\":\"\",\"data\":{\"order_id\":\"100\","
				+ "\"status\":\"COMPLETE\",\"tag\":\"ATFILLED00001\",\"average_price\":1450.5,\"filled_quantity\":10,"
				+ "\"quantity\":10}}").getFirst();

		assertThat(report.tag()).isEqualTo("ATFILLED00001");
		assertThat(report.status()).isEqualTo(OrderStatus.FILLED);
		assertThat(report.fillPrice()).isEqualByComparingTo("1450.5");
	}

	@Test
	void errorsAndOtherMessagesAreNotUpdates() {
		assertThat(socket.read("{\"type\":\"error\",\"data\":\"Invalid access token\"}")).isEmpty();
		assertThat(socket.read("{\"type\":\"message\",\"data\":\"hello\"}")).isEmpty();
		assertThat(socket.read("{\"type\":\"order\",\"data\":\"not an order\"}")).isEmpty();
		assertThatThrownBy(() -> socket.read("not json")).isInstanceOf(IllegalArgumentException.class);
	}
}
