package com.algotrade.orderservice.fyers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.ExchangeRules;
import com.algotrade.orderservice.broker.http.BrokerCalls;
import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.http.BrokerReadException;
import com.algotrade.orderservice.broker.http.BrokerRequest;
import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.CancelRequest;
import com.algotrade.orderservice.broker.model.ModifyRequest;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.broker.port.BrokerOrders;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.orderservice.trading.OrderType;

/**
 * Fyers's orders through API v3's sync endpoints, which answer with the order's id: every type (MARKET,
 * LIMIT, SL, SL-M), product (CNC, INTRADAY, MARGIN, MTF) and validity (DAY, IOC), for now or for the next
 * session (offline), placed, changed, cancelled and found again by our tag. What Fyers's answers mean is
 * {@link FyersAnswers}'s.
 */
final class FyersOrders implements BrokerOrders {

	private static final String SYNC = "/orders/sync";
	/** Fyers: 1 to 30 letters and digits, and not a word it uses itself. */
	private static final Pattern TAG = Pattern.compile("(?!(?i:Untagged)$)(?!GTT)[A-Za-z0-9]{1,30}");
	private static final Pattern ORDER_ID = Pattern.compile("[0-9]{1,30}");

	private final BrokerCalls calls;
	private final FyersSymbols symbols;

	FyersOrders(BrokerCalls calls, FyersSymbols symbols) {
		this.calls = calls;
		this.symbols = symbols;
	}

	@Override
	public SendResult place(OrderRequest request) {
		Map<String, Object> order;
		try {
			order = order(request);
		} catch (IllegalArgumentException e) {
			return BrokerCalls.notSent(e);
		}
		return calls.send(request.userId(), BrokerRequest.json(HttpMethod.POST, SYNC, order),
				answer -> BrokerCalls.acceptedWith(answer.path(Fyers.ID)), "place " + request.tag());
	}

	@Override
	public SendResult cancel(CancelRequest request) {
		String id = request.brokerOrderId();
		if (!isOrderId(id)) {
			return calls.notAnId("order", id);
		}
		return calls.send(request.userId(), BrokerRequest.delete("/orders/" + id + "/sync"),
				answer -> new SendResult.Accepted(id), "cancel " + id);
	}

	/** The order's type is always sent with its new quantity and prices; what is left out keeps its value. */
	@Override
	public SendResult modify(ModifyRequest request) {
		String id = request.brokerOrderId();
		if (!isOrderId(id)) {
			return calls.notAnId("order", id);
		}
		Map<String, Object> change = new LinkedHashMap<>();
		try {
			ExchangeRules.checkQuantity(request.quantity());
			change.put(Fyers.ID, id);
			change.put(Fyers.QUANTITY, request.quantity());
			prices(change, request.type(), request.limitPrice(), request.triggerPrice());
		} catch (IllegalArgumentException e) {
			return BrokerCalls.notSent(e);
		}
		return calls.send(request.userId(), BrokerRequest.json(HttpMethod.PATCH, SYNC, change),
				answer -> new SendResult.Accepted(id), "modify " + id);
	}

	/** Today's order that carries our tag; the latest if (oddly) more than one. */
	@Override
	public Optional<BrokerOrderReport> findByTag(long userId, String tag) {
		return orderBook(userId).stream().filter(o -> tag.equals(o.tag())).reduce((first, second) -> second);
	}

	/** Today's order with Fyers's own id (an order a GTT placed carries no tag of ours). */
	@Override
	public Optional<BrokerOrderReport> findByBrokerOrderId(long userId, String brokerOrderId) {
		return orderBook(userId).stream().filter(o -> o.brokerOrderId() != null && o.brokerOrderId().equals(brokerOrderId))
				.findFirst();
	}

	/** Every order in today's order book, in our terms. */
	List<BrokerOrderReport> orderBook(long userId) {
		return orderBookNodes(userId).stream().map(FyersOrders::report).toList();
	}

	List<JsonNode> orderBookNodes(long userId) {
		return book(calls.read(userId, BrokerRequest.get("/orders"), "order book"), "order book");
	}

	/** The {@code orderBook} list Fyers answers orders and GTTs with. */
	static List<JsonNode> book(JsonNode answer, String what) {
		JsonNode book = answer.path(Fyers.ORDER_BOOK);
		if (!book.isArray()) {
			throw new BrokerReadException("Fyers's " + what + " is not a list");
		}
		List<JsonNode> orders = new ArrayList<>();
		book.forEach(orders::add);
		return orders;
	}

	// ---------------------------------------------------------------- mapping

	/**
	 * One order of the order book, or of the order socket, which names the same fields its own way.
	 * Fyers does not say when a stop's trigger was reached, so a report never says it either.
	 */
	static BrokerOrderReport report(JsonNode order) {
		int fyersStatus = Fyers.either(order, "status", "org_ord_status").asInt(0);
		int left = Fyers.either(order, "remainingQuantity", "qty_remaining").asInt(0);
		OrderStatus status = status(fyersStatus, left);
		JsonNode filled = Fyers.either(order, "filledQty", "qty_filled");
		return new BrokerOrderReport(
				BrokerJson.text(order.path(Fyers.ID)),
				tag(BrokerJson.text(Fyers.either(order, Fyers.ORDER_TAG, "ordertag"))),
				status,
				status == OrderStatus.FILLED
						? BrokerJson.positive(Fyers.either(order, "tradedPrice", "price_traded")) : null,
				word(fyersStatus),
				BrokerJson.message(Fyers.either(order, "message", "oms_msg"), null),
				filled.isNumber() ? Integer.valueOf(filled.asInt()) : null,
				BrokerJson.positive(Fyers.either(order, Fyers.LIMIT_PRICE, "price_limit")),
				BrokerJson.positive(Fyers.either(order, Fyers.STOP_PRICE, "price_stop")));
	}

	/** Anything not final is OPEN: at the exchange, or on its way. A fill with units left is still going on. */
	static OrderStatus status(int fyers, int unitsLeft) {
		return switch (fyers) {
			case 1, 7 -> OrderStatus.CANCELLED;
			case 2 -> unitsLeft > 0 ? OrderStatus.OPEN : OrderStatus.FILLED;
			case 5 -> OrderStatus.REJECTED;
			default -> OrderStatus.OPEN;
		};
	}

	/** Fyers's numbers as its order book page words them. */
	static String word(int fyers) {
		return switch (fyers) {
			case 1 -> "CANCELLED";
			case 2 -> "TRADED";
			case 4 -> "TRANSIT";
			case 5 -> "REJECTED";
			case 6 -> "PENDING";
			case 7 -> "EXPIRED";
			default -> "STATUS " + fyers;
		};
	}

	/** The tag we gave; null for an order of Fyers's own apps, or one a GTT placed. */
	private static String tag(String fyers) {
		return fyers == null || !fyers.startsWith(Fyers.OUR_TAG) || fyers.startsWith(Fyers.GTT_TAG) ? null
				: fyers.substring(Fyers.OUR_TAG.length());
	}

	private Map<String, Object> order(OrderRequest request) {
		OrderOptions options = request.options();
		if (request.tag() == null || !TAG.matcher(request.tag()).matches()) {
			throw new IllegalArgumentException("the tag must be 1-30 letters and digits.");
		}
		ExchangeRules.checkQuantity(request.quantity());
		FyersRules.check(request.instrument(), request.type(), options, request.quantity());
		Map<String, Object> order = new LinkedHashMap<>();
		order.put(Fyers.SYMBOL, symbols.toFyers(request.instrument()));
		order.put(Fyers.QUANTITY, request.quantity());
		order.put(Fyers.SIDE, Fyers.side(request.side()));
		order.put(Fyers.PRODUCT_TYPE, Fyers.product(options.product()));
		prices(order, request.type(), request.limitPrice(), request.triggerPrice());
		order.put("disclosedQty", options.disclosedQuantity() == null ? 0 : options.disclosedQuantity());
		order.put("validity", options.validity().name());
		order.put("offlineOrder", options.variety() == Variety.AMO);
		order.put(Fyers.ORDER_TAG, request.tag());
		return order;
	}

	/** The order type with the prices it carries; 0 for those it does not. */
	private static void prices(Map<String, Object> order, OrderType type, BigDecimal limit, BigDecimal trigger) {
		boolean stop = type == OrderType.SL || type == OrderType.SL_M;
		boolean limited = type == OrderType.LIMIT || type == OrderType.SL;
		order.put(Fyers.TYPE, Fyers.type(type));
		order.put(Fyers.LIMIT_PRICE, limited ? Fyers.price(limit, "a limit order needs a price.") : BigDecimal.ZERO);
		order.put(Fyers.STOP_PRICE, stop ? Fyers.price(trigger, "a stop order needs a trigger price.") : BigDecimal.ZERO);
	}

	private static boolean isOrderId(String id) {
		return id != null && ORDER_ID.matcher(id).matches();
	}
}
