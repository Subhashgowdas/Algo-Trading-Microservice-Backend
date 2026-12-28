package com.algotrade.orderservice.fyers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.ExchangeRules;
import com.algotrade.orderservice.broker.http.BrokerCalls;
import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.http.BrokerRequest;
import com.algotrade.orderservice.broker.model.GttReport;
import com.algotrade.orderservice.broker.model.GttRequest;
import com.algotrade.orderservice.broker.model.GttRequest.Leg;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.GttOrders;
import com.algotrade.orderservice.trading.OrderType;

/**
 * Fyers's GTT orders ({@code /gtt/orders}): one trigger, or two of which the first to be reached ends the
 * other (OCO), each placing a LIMIT order.
 * <p>
 * Two things differ from what AlgoTrade is used to. In an OCO, Fyers's leg1 is the trigger <em>above</em> the
 * market and leg2 the one below; ours come in rising order. And Fyers does not say which order a GTT placed:
 * it is looked for in the day's order book by what it is, and while it cannot be told apart nothing is
 * claimed ({@link GttReport.Status#UNCLEAR}), because a position protected twice could be sold twice.
 */
final class FyersGtt implements GttOrders {

	private static final String SYNC = "/gtt/orders/sync";
	/** Goes with every GTT, so the orders it places can be told from those of Fyers's own apps. */
	private static final String TAG = "ALGOTRADE";
	private static final Pattern GTT_ID = Pattern.compile("[0-9]{1,30}");
	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final DateTimeFormatter ORDER_TIME = DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss", Locale.ENGLISH);

	private final BrokerCalls calls;
	private final FyersSymbols symbols;
	private final FyersOrders orders;

	FyersGtt(BrokerCalls calls, FyersSymbols symbols, FyersOrders orders) {
		this.calls = calls;
		this.symbols = symbols;
		this.orders = orders;
	}

	@Override
	public SendResult placeGtt(GttRequest request) {
		Map<String, Object> gtt = new LinkedHashMap<>();
		try {
			Leg first = checked(request);
			gtt.put(Fyers.SIDE, Fyers.side(first.side()));
			gtt.put(Fyers.SYMBOL, symbols.toFyers(request.instrument()));
			gtt.put(Fyers.PRODUCT_TYPE, Fyers.product(first.product()));
			gtt.put("orderInfo", legs(request));
			gtt.put(Fyers.ORDER_TAG, TAG);
		} catch (IllegalArgumentException e) {
			return BrokerCalls.notSent(e);
		}
		return calls.send(request.userId(), BrokerRequest.json(HttpMethod.POST, SYNC, gtt),
				answer -> BrokerCalls.acceptedWith(answer.path(Fyers.ID)), "place GTT on " + request.instrument());
	}

	@Override
	public SendResult modifyGtt(String gttId, GttRequest request) {
		if (!isId(gttId)) {
			return calls.notAnId("GTT", gttId);
		}
		Map<String, Object> change;
		try {
			checked(request);
			change = Map.of(Fyers.ID, gttId, "orderInfo", legs(request));
		} catch (IllegalArgumentException e) {
			return BrokerCalls.notSent(e);
		}
		return calls.send(request.userId(), BrokerRequest.json(HttpMethod.PATCH, SYNC, change),
				answer -> new SendResult.Accepted(gttId), "modify GTT " + gttId);
	}

	@Override
	public SendResult deleteGtt(long userId, String gttId) {
		if (!isId(gttId)) {
			return calls.notAnId("GTT", gttId);
		}
		return calls.send(userId, BrokerRequest.json(HttpMethod.DELETE, SYNC, Map.of(Fyers.ID, gttId)),
				answer -> new SendResult.Accepted(gttId), "delete GTT " + gttId);
	}

	/** Fyers's list keeps its own time: a GTT that is on it no more may have fired, so its end is unclear. */
	@Override
	public Optional<GttReport> findGtt(long userId, String gttId) {
		for (JsonNode gtt : list(userId)) {
			if (gttId.equals(BrokerJson.text(gtt.path(Fyers.ID)))) {
				return Optional.of(report(userId, gtt));
			}
		}
		return Optional.of(new GttReport(gttId, GttReport.Status.UNCLEAR, "not listed", List.of()));
	}

	@Override
	public Optional<GttReport> findLike(GttRequest request, Instant since) {
		GttReport found = null;
		for (JsonNode gtt : list(request.userId())) {
			GttReport report = active(gtt);
			long created = gtt.path("create_time_epoch").asLong(0);
			if (report != null && FyersSymbols.fromFyers(gtt).filter(request.instrument()::equals).isPresent()
					&& (created == 0 || Instant.ofEpochSecond(created).isAfter(since.minusSeconds(60)))
					&& sameLegs(gtt, request)) {
				found = report;
			}
		}
		return Optional.ofNullable(found);
	}

	private List<JsonNode> list(long userId) {
		return FyersOrders.book(calls.read(userId, BrokerRequest.get("/gtt/orders"), "GTT list"), "GTT list");
	}

	// ---------------------------------------------------------------- mapping

	/** Fyers has one side and one product for the whole GTT, so its first leg says both. */
	private static Leg checked(GttRequest request) {
		Leg first = request.legs().getFirst();
		for (Leg leg : request.legs()) {
			ExchangeRules.checkQuantity(leg.quantity());
			if (leg.product() == Product.MIS) {
				throw new IllegalArgumentException("a GTT is for delivery or carry-forward products, not MIS.");
			}
			if (leg.side() != first.side() || leg.product() != first.product()) {
				throw new IllegalArgumentException("both legs of a GTT are the same side and product at Fyers.");
			}
			FyersRules.check(request.instrument(), OrderType.LIMIT, OrderOptions.regular(leg.product()), leg.quantity());
		}
		return first;
	}

	private static Map<String, Object> legs(GttRequest request) {
		List<Leg> rising = request.legs();
		return request.twoLeg() ? Map.of("leg1", leg(rising.get(1)), "leg2", leg(rising.get(0)))
				: Map.of("leg1", leg(rising.getFirst()));
	}

	private static Map<String, Object> leg(Leg leg) {
		return Map.of("price", Fyers.price(leg.limit(), "a GTT leg needs its limit price."),
				"triggerPrice", Fyers.price(leg.trigger(), "a GTT leg needs its trigger."),
				Fyers.QUANTITY, leg.quantity(), Fyers.TYPE, Fyers.type(OrderType.LIMIT));
	}

	private static boolean twoLeg(JsonNode gtt) {
		return gtt.path("gtt_oco_ind").asInt(1) == 2;
	}

	/** The report of a GTT that waits for its price; null for any other. */
	private static GttReport active(JsonNode gtt) {
		int status = gtt.path("ord_status").asInt(0);
		return status == 4 || status == 6
				? new GttReport(BrokerJson.text(gtt.path(Fyers.ID)), GttReport.Status.ACTIVE, FyersOrders.word(status),
						legs(gtt, -1, null))
				: null;
	}

	private GttReport report(long userId, JsonNode gtt) {
		GttReport waiting = active(gtt);
		if (waiting != null) {
			return waiting;
		}
		int status = gtt.path("ord_status").asInt(0);
		String id = BrokerJson.text(gtt.path(Fyers.ID));
		if (status == 1 || status == 5 || status == 7) {
			return new GttReport(id, GttReport.Status.ENDED, FyersOrders.word(status), legs(gtt, -1, null));
		}
		for (int leg = 0; leg < (twoLeg(gtt) ? 2 : 1); leg++) {
			Optional<String> order = orderOf(userId, gtt, leg);
			if (order.isPresent()) {
				return new GttReport(id, GttReport.Status.TRIGGERED, "TRIGGERED", legs(gtt, leg, order.get()));
			}
		}
		return new GttReport(id, GttReport.Status.UNCLEAR, "TRIGGERED", legs(gtt, -1, null));
	}

	/**
	 * The legs in rising order of trigger.
	 *
	 * @param fired the leg that fired, -1 for none
	 */
	private static List<GttReport.Leg> legs(JsonNode gtt, int fired, String orderId) {
		List<GttReport.Leg> legs = new ArrayList<>();
		for (int i = 0; i < (twoLeg(gtt) ? 2 : 1); i++) {
			boolean mine = i == fired;
			legs.add(new GttReport.Leg(BrokerJson.positive(gtt.path(field(gtt, i, "trigger"))),
					BrokerJson.positive(gtt.path(field(gtt, i, "limit"))), mine, mine ? orderId : null, false, null));
		}
		return legs;
	}

	/** Our leg {@code i} (rising) of two is Fyers's leg2 when it is the lower one: price2_trigger, price2_limit. */
	private static String field(JsonNode gtt, int i, String what) {
		return (twoLeg(gtt) && i == 0 ? "price2_" : "price_") + what;
	}

	private static int quantity(JsonNode gtt, int i) {
		return gtt.path(twoLeg(gtt) && i == 0 ? "qty2" : Fyers.QUANTITY).asInt(0);
	}

	/**
	 * The order this leg placed: today's latest with its symbol, side, product, quantity and limit, made after
	 * the GTT, that neither AlgoTrade nor another app placed as an order of its own.
	 */
	private Optional<String> orderOf(long userId, JsonNode gtt, int leg) {
		Instant made = Instant.ofEpochSecond(gtt.path("create_time_epoch").asLong(0));
		BigDecimal limit = BrokerJson.positive(gtt.path(field(gtt, leg, "limit")));
		return orders.orderBookNodes(userId).stream()
				.filter(o -> same(o, Fyers.SYMBOL, gtt, Fyers.SYMBOL) && same(o, Fyers.SIDE, gtt, "tran_side")
						&& same(o, Fyers.PRODUCT_TYPE, gtt, "product_type"))
				.filter(o -> o.path(Fyers.QUANTITY).asInt(0) == quantity(gtt, leg)
						&& BrokerJson.same(o.path(Fyers.LIMIT_PRICE), limit))
				.filter(o -> placedByFyers(BrokerJson.text(o.path(Fyers.ORDER_TAG))))
				.filter(o -> !orderTime(BrokerJson.text(o.path("orderDateTime"))).isBefore(made))
				.map(o -> BrokerJson.text(o.path(Fyers.ID)))
				.reduce((first, second) -> second);
	}

	private static boolean placedByFyers(String tag) {
		return tag == null || tag.startsWith(Fyers.GTT_TAG) || !tag.startsWith(Fyers.OUR_TAG);
	}

	private static boolean same(JsonNode a, String field, JsonNode b, String other) {
		String value = BrokerJson.text(a.path(field));
		return value != null && value.equals(BrokerJson.text(b.path(other)));
	}

	private static boolean sameLegs(JsonNode gtt, GttRequest request) {
		if (twoLeg(gtt) != request.twoLeg()
				|| gtt.path("tran_side").asInt(0) != Fyers.side(request.legs().getFirst().side())) {
			return false;
		}
		for (int i = 0; i < request.legs().size(); i++) {
			Leg leg = request.legs().get(i);
			if (!BrokerJson.same(gtt.path(field(gtt, i, "trigger")), leg.trigger())
					|| !BrokerJson.same(gtt.path(field(gtt, i, "limit")), leg.limit()) || quantity(gtt, i) != leg.quantity()) {
				return false;
			}
		}
		return true;
	}

	/** An order without a readable time counts as new: it is of today, and the rest of it matched. */
	private static Instant orderTime(String text) {
		try {
			return text == null ? Instant.MAX : LocalDateTime.parse(text, ORDER_TIME).atZone(IST).toInstant();
		} catch (DateTimeParseException e) {
			return Instant.MAX;
		}
	}

	private static boolean isId(String gttId) {
		return gttId != null && GTT_ID.matcher(gttId).matches();
	}
}
