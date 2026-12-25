package com.algotrade.orderservice.zerodha;

import java.util.Optional;

import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.model.ConvertRequest;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.PositionConversion;
import com.algotrade.orderservice.trading.OrderType;

/** Re-booking a Zerodha position in another product (/portfolio/positions). */
final class ZerodhaConversion implements PositionConversion {

	private static final String POSITIONS = "/portfolio/positions";

	private final KiteCalls calls;

	ZerodhaConversion(KiteCalls calls) {
		this.calls = calls;
	}

	/**
	 * PUT /portfolio/positions with exchange, tradingsymbol, transaction_type (BUY: a long
	 * position), position_type (day or overnight), quantity, old_product and new_product.
	 */
	@Override
	public SendResult convert(ConvertRequest request) {
		String[] name;
		try {
			name = ZerodhaRules.split(request.instrument());
			ZerodhaRules.check(name[0], OrderType.LIMIT, OrderOptions.regular(request.to()), request.quantity());
		} catch (IllegalArgumentException e) {
			return ZerodhaOrders.notSent(e);
		}
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add(Kite.EXCHANGE, name[0]);
		form.add(Kite.TRADINGSYMBOL, name[1]);
		form.add(Kite.TRANSACTION_TYPE, request.side().name());
		form.add("position_type", request.overnight() ? "overnight" : "day");
		form.add(Kite.QUANTITY, String.valueOf(request.quantity()));
		form.add("old_product", request.from().name());
		form.add("new_product", request.to().name());
		return calls.send(request.userId(), KiteRequest.put(POSITIONS, form),
				data -> new SendResult.Accepted(request.instrument()),
				"convert " + request.instrument() + " to " + request.to());
	}

	/** GET /portfolio/positions: the net quantity in that product (0 when there is none). */
	@Override
	public Optional<Integer> positionQuantity(long userId, String instrument, Product product) {
		String[] name = ZerodhaRules.split(instrument);
		JsonNode data = calls.read(userId, KiteRequest.get(POSITIONS), "positions");
		int quantity = 0;
		for (JsonNode p : data.path("net")) {
			if (name[0].equals(KiteClient.text(p.path(Kite.EXCHANGE)))
					&& name[1].equals(KiteClient.text(p.path(Kite.TRADINGSYMBOL)))
					&& product.name().equals(KiteClient.text(p.path(Kite.PRODUCT)))) {
				quantity += p.path(Kite.QUANTITY).asInt();
			}
		}
		return Optional.of(quantity);
	}
}
