package com.algotrade.orderservice.zerodha;

import java.util.Optional;

import org.springframework.http.HttpMethod;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.InstrumentName;
import com.algotrade.orderservice.broker.http.BrokerCalls;
import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.http.BrokerRequest;
import com.algotrade.orderservice.broker.model.ConvertRequest;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.PositionConversion;
import com.algotrade.orderservice.trading.OrderType;

/** Re-booking a Zerodha position in another product (/portfolio/positions). */
final class ZerodhaConversion implements PositionConversion {

	private static final String POSITIONS = "/portfolio/positions";

	private final BrokerCalls calls;

	ZerodhaConversion(BrokerCalls calls) {
		this.calls = calls;
	}

	/**
	 * PUT /portfolio/positions with exchange, tradingsymbol, transaction_type (BUY: a long
	 * position), position_type (day or overnight), quantity, old_product and new_product.
	 */
	@Override
	public SendResult convert(ConvertRequest request) {
		InstrumentName name;
		try {
			name = ZerodhaRules.name(request.instrument());
			ZerodhaRules.check(name.exchange(), OrderType.LIMIT, OrderOptions.regular(request.to()), request.quantity());
		} catch (IllegalArgumentException e) {
			return BrokerCalls.notSent(e);
		}
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add(Kite.EXCHANGE, name.exchange().name());
		form.add(Kite.TRADINGSYMBOL, name.symbol());
		form.add(Kite.TRANSACTION_TYPE, request.side().name());
		form.add("position_type", request.overnight() ? "overnight" : "day");
		form.add(Kite.QUANTITY, String.valueOf(request.quantity()));
		form.add("old_product", request.from().name());
		form.add("new_product", request.to().name());
		return calls.send(request.userId(), BrokerRequest.form(HttpMethod.PUT, POSITIONS, form),
				data -> new SendResult.Accepted(request.instrument()),
				"convert " + request.instrument() + " to " + request.to());
	}

	/** GET /portfolio/positions: the net quantity in that product (0 when there is none). */
	@Override
	public Optional<Integer> positionQuantity(long userId, String instrument, Product product) {
		InstrumentName name = ZerodhaRules.name(instrument);
		JsonNode data = calls.read(userId, BrokerRequest.get(POSITIONS), "positions");
		int quantity = 0;
		for (JsonNode p : data.path("net")) {
			if (name.exchange().name().equals(BrokerJson.text(p.path(Kite.EXCHANGE)))
					&& name.symbol().equals(BrokerJson.text(p.path(Kite.TRADINGSYMBOL)))
					&& product.name().equals(BrokerJson.text(p.path(Kite.PRODUCT)))) {
				quantity += p.path(Kite.QUANTITY).asInt();
			}
		}
		return Optional.of(quantity);
	}
}
