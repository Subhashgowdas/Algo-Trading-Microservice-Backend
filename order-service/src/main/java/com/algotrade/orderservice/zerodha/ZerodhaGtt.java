package com.algotrade.orderservice.zerodha;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.http.HttpMethod;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.orderservice.broker.InstrumentName;
import com.algotrade.orderservice.broker.http.BrokerCalls;
import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.http.BrokerReadException;
import com.algotrade.orderservice.broker.http.BrokerRequest;
import com.algotrade.orderservice.broker.model.GttReport;
import com.algotrade.orderservice.broker.model.GttRequest;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.GttOrders;
import com.algotrade.orderservice.trading.OrderType;

/**
 * Zerodha's GTT triggers (/gtt/triggers): single or two-leg, each leg a LIMIT order Kite places
 * when its trigger is reached.
 */
final class ZerodhaGtt implements GttOrders {

	private static final Pattern GTT_ID = Pattern.compile("[0-9]{1,20}");
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final DateTimeFormatter KITE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
	private static final String TRIGGERS = "/gtt/triggers";

	private final BrokerCalls calls;

	ZerodhaGtt(BrokerCalls calls) {
		this.calls = calls;
	}

	/**
	 * POST /gtt/triggers, form fields {@code type} (single or two-leg), {@code condition} and
	 * {@code orders} (JSON). Each leg is a LIMIT order; GTT legs can be nothing else.
	 */
	@Override
	public SendResult placeGtt(GttRequest request) {
		MultiValueMap<String, String> form;
		try {
			form = form(request);
		} catch (IllegalArgumentException e) {
			return BrokerCalls.notSent(e);
		}
		return calls.send(request.userId(), BrokerRequest.form(HttpMethod.POST, TRIGGERS, form),
				data -> BrokerCalls.acceptedWith(data.path("trigger_id")), "place GTT on " + request.instrument());
	}

	/** PUT /gtt/triggers/:id with the whole GTT as it should be. */
	@Override
	public SendResult modifyGtt(String gttId, GttRequest request) {
		if (!isId(gttId)) {
			return calls.notAnId("GTT", gttId);
		}
		MultiValueMap<String, String> form;
		try {
			form = form(request);
		} catch (IllegalArgumentException e) {
			return BrokerCalls.notSent(e);
		}
		return calls.send(request.userId(), BrokerRequest.form(HttpMethod.PUT, TRIGGERS + "/" + gttId, form),
				data -> new SendResult.Accepted(gttId), "modify GTT " + gttId);
	}

	@Override
	public SendResult deleteGtt(long userId, String gttId) {
		if (!isId(gttId)) {
			return calls.notAnId("GTT", gttId);
		}
		return calls.send(userId, BrokerRequest.delete(TRIGGERS + "/" + gttId),
				data -> new SendResult.Accepted(gttId), "delete GTT " + gttId);
	}

	/** GET /gtt/triggers/:id, which answers whatever the GTT's age or state. */
	@Override
	public Optional<GttReport> findGtt(long userId, String gttId) {
		if (!isId(gttId)) {
			return Optional.empty();
		}
		return calls.readIfFound(userId, BrokerRequest.get(TRIGGERS + "/" + gttId), "GTT " + gttId)
				.filter(JsonNode::isObject).map(ZerodhaGtt::report);
	}

	/** GET /gtt/triggers (active ones and the last 7 days'): an active one with these legs, made since then. */
	@Override
	public Optional<GttReport> findLike(GttRequest request, Instant since) {
		JsonNode all = calls.read(request.userId(), BrokerRequest.get(TRIGGERS), "GTT list");
		if (!all.isArray()) {
			throw new BrokerReadException("GTT list: not a list");
		}
		InstrumentName name = ZerodhaRules.name(request.instrument());
		GttReport found = null;
		for (JsonNode gtt : all) {
			JsonNode condition = gtt.path("condition");
			if (!name.exchange().name().equals(BrokerJson.text(condition.path(Kite.EXCHANGE)))
					|| !name.symbol().equals(BrokerJson.text(condition.path(Kite.TRADINGSYMBOL)))
					|| !"active".equals(BrokerJson.text(gtt.path(Kite.STATUS)))) {
				continue;
			}
			Instant created = kiteTime(BrokerJson.text(gtt.path("created_at")));
			if (created != null && created.isBefore(since.minusSeconds(60))) {
				continue;
			}
			if (sameLegs(gtt, condition.path("trigger_values"), request.legs())) {
				found = report(gtt);
			}
		}
		return Optional.ofNullable(found);
	}

	private static boolean sameLegs(JsonNode gtt, JsonNode triggers, List<GttRequest.Leg> legs) {
		JsonNode orders = gtt.path("orders");
		if (orders.size() != legs.size() || triggers.size() != legs.size()) {
			return false;
		}
		for (int i = 0; i < legs.size(); i++) {
			GttRequest.Leg leg = legs.get(i);
			JsonNode order = orders.get(i);
			if (!BrokerJson.same(triggers.get(i), leg.trigger()) || !BrokerJson.same(order.path(Kite.PRICE), leg.limit())
					|| order.path(Kite.QUANTITY).asInt() != leg.quantity()
					|| !leg.side().name().equals(BrokerJson.text(order.path(Kite.TRANSACTION_TYPE)))) {
				return false;
			}
		}
		return true;
	}

	private static MultiValueMap<String, String> form(GttRequest request) {
		InstrumentName name = ZerodhaRules.name(request.instrument());
		if (request.lastPrice() == null || request.lastPrice().signum() <= 0) {
			throw new IllegalArgumentException("a GTT needs the last price.");
		}
		var condition = JSON.createObjectNode();
		condition.put(Kite.EXCHANGE, name.exchange().name());
		condition.put(Kite.TRADINGSYMBOL, name.symbol());
		var triggers = condition.putArray("trigger_values");
		var orders = JSON.createArrayNode();
		for (GttRequest.Leg leg : request.legs()) {
			if (leg.quantity() < 1) {
				throw new IllegalArgumentException("the quantity must be at least 1.");
			}
			if (leg.product() == Product.MIS) {
				throw new IllegalArgumentException("a GTT is for delivery or carry-forward products, not MIS.");
			}
			ZerodhaRules.check(name.exchange(), OrderType.LIMIT, OrderOptions.regular(leg.product()), leg.quantity());
			triggers.add(new BigDecimal(BrokerJson.price(leg.trigger(), "a GTT leg needs its trigger.")));
			var order = orders.addObject();
			order.put(Kite.EXCHANGE, name.exchange().name());
			order.put(Kite.TRADINGSYMBOL, name.symbol());
			order.put(Kite.TRANSACTION_TYPE, leg.side().name());
			order.put(Kite.QUANTITY, leg.quantity());
			order.put(Kite.ORDER_TYPE, Kite.orderType(OrderType.LIMIT));
			order.put(Kite.PRODUCT, leg.product().name());
			order.put(Kite.PRICE, new BigDecimal(BrokerJson.price(leg.limit(), "a GTT leg needs its limit price.")));
		}
		condition.put("last_price", new BigDecimal(BrokerJson.price(request.lastPrice(), "a GTT needs the last price.")));
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("type", request.twoLeg() ? "two-leg" : "single");
		form.add("condition", JSON.writeValueAsString(condition));
		form.add("orders", JSON.writeValueAsString(orders));
		return form;
	}

	static GttReport report(JsonNode gtt) {
		String kiteStatus = BrokerJson.text(gtt.path(Kite.STATUS));
		GttReport.Status status = switch (kiteStatus == null ? "" : kiteStatus.toLowerCase(Locale.ROOT)) {
			case "active" -> GttReport.Status.ACTIVE;
			case "triggered" -> GttReport.Status.TRIGGERED;
			default -> GttReport.Status.ENDED; // disabled, expired, cancelled, rejected, deleted
		};
		JsonNode triggers = gtt.path("condition").path("trigger_values");
		List<GttReport.Leg> legs = new ArrayList<>();
		JsonNode orders = gtt.path("orders");
		for (int i = 0; i < orders.size(); i++) {
			JsonNode order = orders.get(i);
			JsonNode result = order.path("result");
			boolean fired = result.isObject();
			JsonNode orderResult = result.path("order_result");
			String orderId = BrokerJson.text(orderResult.path(Kite.ORDER_ID));
			if (orderId != null && orderId.isBlank()) {
				orderId = null;
			}
			boolean refused = fired && (orderId == null || "failed".equalsIgnoreCase(BrokerJson.text(orderResult.path(Kite.STATUS))));
			legs.add(new GttReport.Leg(BrokerJson.positive(triggers.path(i)), BrokerJson.positive(order.path(Kite.PRICE)), fired,
					refused ? null : orderId, refused, BrokerJson.text(orderResult.path("rejection_reason"))));
		}
		return new GttReport(BrokerJson.text(gtt.path("id")), status, kiteStatus, legs);
	}

	private static boolean isId(String gttId) {
		return gttId != null && GTT_ID.matcher(gttId).matches();
	}

	private static Instant kiteTime(String text) {
		if (text == null) {
			return null;
		}
		try {
			return LocalDateTime.parse(text, KITE_TIME).atZone(IST).toInstant();
		} catch (DateTimeParseException e) {
			return null;
		}
	}
}
