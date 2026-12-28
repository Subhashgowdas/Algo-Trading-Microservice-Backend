package com.algotrade.orderservice.fyers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.trading.OrderStatus;

/** Fyers's order socket: the token stays out of the address, and its own field names are read. */
class FyersOrderSocketTest {

	FyersOrderSocket socket = new FyersOrderSocket(URI.create("wss://socket.fyers.test/trade/v3"));

	@Test
	void theTokenGoesInAHeader() {
		var address = socket.address(FyersApi.SESSION);

		assertThat(address.uri()).hasToString("wss://socket.fyers.test/trade/v3");
		assertThat(address.headers()).containsEntry("Authorization", "APPID-200:fyers_token");
		assertThat(socket.hello()).contains("SUB_ORD").contains("orders");
	}

	@Test
	void anUpdateIsReadInTheSocketsOwnWords() {
		BrokerOrderReport report = socket.read("""
				{"s":"ok","orders":{"client_id":"XX1","id":"23080400089344","id_fyers":"1b30","id_exchange":"11","qty":10,
				 "qty_remaining":0,"qty_filled":10,"price_limit":7.95,"price_stop":0,"price_traded":7.9,"ord_type":1,
				 "symbol":"NSE:IDEA-EQ","exchange":10,"segment":10,"oms_msg":"","product_type":"INTRADAY","tran_side":-1,
				 "ord_status":90,"org_ord_status":2,"ordertag":"1:ATABC123XYZ456"}}""").getFirst();

		assertThat(report.brokerOrderId()).isEqualTo("23080400089344");
		assertThat(report.tag()).isEqualTo("ATABC123XYZ456");
		assertThat(report.status()).isEqualTo(OrderStatus.FILLED);
		assertThat(report.fillPrice()).isEqualByComparingTo("7.9");
		assertThat(report.limitPrice()).isEqualByComparingTo("7.95");
	}

	@Test
	void whatIsNotAnOrderIsNoUpdate() {
		assertThat(socket.read("pong")).isEmpty();
		assertThat(socket.read("{\"code\":1605,\"message\":\"Successfully subscribed\",\"s\":\"ok\"}")).isEmpty();
		assertThat(socket.read("{\"s\":\"ok\",\"positions\":{\"symbol\":\"NSE:IDEA-EQ\"}}")).isEmpty();
		assertThatThrownBy(() -> socket.read("<html>")).isInstanceOf(IllegalArgumentException.class);
	}
}
