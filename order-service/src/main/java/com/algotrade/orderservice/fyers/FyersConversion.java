package com.algotrade.orderservice.fyers;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.http.BrokerCalls;
import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.http.BrokerRequest;
import com.algotrade.orderservice.broker.model.ConvertRequest;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.PositionConversion;
import com.algotrade.orderservice.trading.OrderType;

/**
 * Re-booking a Fyers position in another product ({@code POST /positions}). Fyers converts intraday and
 * margin positions only: never one in CNC or MTF, and never into MTF.
 */
final class FyersConversion implements PositionConversion {

	private static final String POSITIONS = "/positions";

	private final BrokerCalls calls;
	private final FyersSymbols symbols;

	FyersConversion(BrokerCalls calls, FyersSymbols symbols) {
		this.calls = calls;
		this.symbols = symbols;
	}

	@Override
	public SendResult convert(ConvertRequest request) {
		Map<String, Object> change = new LinkedHashMap<>();
		try {
			if (request.from() == Product.CNC || request.from() == Product.MTF) {
				throw new IllegalArgumentException("Fyers does not convert a position held in " + request.from() + ".");
			}
			if (request.to() == Product.MTF) {
				throw new IllegalArgumentException("Fyers does not convert a position into MTF.");
			}
			FyersRules.check(request.instrument(), OrderType.LIMIT, OrderOptions.regular(request.to()), request.quantity());
			change.put(Fyers.SYMBOL, symbols.toFyers(request.instrument()) + "-" + Fyers.product(request.from()));
		} catch (IllegalArgumentException e) {
			return BrokerCalls.notSent(e);
		}
		change.put("overnight", request.overnight() ? 1 : 0);
		change.put("positionSide", Fyers.side(request.side()));
		change.put("convertQty", request.quantity());
		change.put("convertFrom", Fyers.product(request.from()));
		change.put("convertTo", Fyers.product(request.to()));
		return calls.send(request.userId(), BrokerRequest.json(HttpMethod.POST, POSITIONS, change),
				answer -> new SendResult.Accepted(request.instrument()),
				"convert " + request.instrument() + " to " + request.to());
	}

	/** The net quantity in that product (0 when there is none). */
	@Override
	public Optional<Integer> positionQuantity(long userId, String instrument, Product product) {
		int quantity = 0;
		for (JsonNode p : calls.read(userId, BrokerRequest.get(POSITIONS), "positions").path("netPositions")) {
			if (Fyers.product(product).equals(BrokerJson.text(p.path(Fyers.PRODUCT_TYPE)))
					&& FyersSymbols.fromFyers(p).filter(instrument::equals).isPresent()) {
				quantity += p.path("netQty").asInt(0);
			}
		}
		return Optional.of(quantity);
	}
}
