package com.algotrade.orderservice.zerodha;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.http.HttpMethod;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.ExchangeRules;
import com.algotrade.orderservice.broker.InstrumentName;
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
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.broker.port.BrokerOrders;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.orderservice.trading.OrderType;

/**
 * Zerodha's orders through Kite Connect v3: every variety (regular, amo, iceberg), type (MARKET,
 * LIMIT, SL, SL-M), product (CNC, MIS, NRML, MTF) and validity (DAY, IOC, TTL), placed, changed,
 * cancelled and found again by our tag. What Kite's answers mean is {@link BrokerCalls}'s.
 */
final class ZerodhaOrders implements BrokerOrders {

	/** Kite: a tag is at most 20 alphanumeric characters. */
	private static final Pattern TAG = Pattern.compile("[A-Za-z0-9]{1,20}");
	private static final Pattern ORDER_ID = Pattern.compile("[0-9]{1,30}");

	private final BrokerCalls calls;
	private final String marketProtection;

	/** @param marketProtection sent with MARKET and SL-M orders (-1: Zerodha picks the band) */
	ZerodhaOrders(BrokerCalls calls, String marketProtection) {
		this.calls = calls;
		this.marketProtection = marketProtection;
	}

	@Override
	public SendResult place(OrderRequest request) {
		MultiValueMap<String, String> form;
		try {
			form = form(request);
		} catch (IllegalArgumentException e) {
			return BrokerCalls.notSent(e);
		}
		return calls.send(request.userId(),
				BrokerRequest.form(HttpMethod.POST, "/orders/" + path(request.options().variety()), form),
				data -> BrokerCalls.acceptedWith(data.path(Kite.ORDER_ID)), "place " + request.tag());
	}

	@Override
	public SendResult cancel(CancelRequest request) {
		String brokerOrderId = request.brokerOrderId();
		if (brokerOrderId == null || !ORDER_ID.matcher(brokerOrderId).matches()) {
			return calls.notAnId("order", brokerOrderId);
		}
		return calls.send(request.userId(),
				BrokerRequest.delete("/orders/" + cancelPath(request) + "/" + brokerOrderId),
				data -> new SendResult.Accepted(brokerOrderId), "cancel " + brokerOrderId);
	}

	/**
	 * PUT /orders/:variety/:order_id with the order's type and quantity and its new price or trigger.
	 * An AMO is changed as amo while it waits for the session, then as regular (as with cancel). An
	 * iceberg is not changed here: its legs are separate orders at the exchange.
	 */
	@Override
	public SendResult modify(ModifyRequest request) {
		String brokerOrderId = request.brokerOrderId();
		if (brokerOrderId == null || !ORDER_ID.matcher(brokerOrderId).matches()) {
			return calls.notAnId("order", brokerOrderId);
		}
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		try {
			if (request.variety() == Variety.ICEBERG) {
				throw new IllegalArgumentException("an iceberg order is changed by cancelling it and placing it again.");
			}
			if (request.quantity() < 1) {
				throw new IllegalArgumentException("the quantity must be at least 1.");
			}
			form.add(Kite.QUANTITY, Integer.toString(request.quantity()));
			prices(form, request.type(), request.limitPrice(), request.triggerPrice(), false);
		} catch (IllegalArgumentException e) {
			return BrokerCalls.notSent(e);
		}
		String variety = cancelPath(new CancelRequest(request.userId(), brokerOrderId, request.variety(),
				request.brokerStatus()));
		return calls.send(request.userId(),
				BrokerRequest.form(HttpMethod.PUT, "/orders/" + variety + "/" + brokerOrderId, form),
				data -> new SendResult.Accepted(brokerOrderId), "modify " + brokerOrderId);
	}

	/** Today's orders from Kite's order book whose tag is ours; the latest if (oddly) more than one. */
	@Override
	public Optional<BrokerOrderReport> findByTag(long userId, String tag) {
		BrokerOrderReport found = null;
		for (JsonNode order : orderBookNodes(userId)) {
			if (hasTag(order, tag)) {
				found = report(order).withTag(tag);
			}
		}
		return Optional.ofNullable(found);
	}

	/** Today's order with Kite's own id (an order a GTT placed carries no tag). */
	@Override
	public Optional<BrokerOrderReport> findByBrokerOrderId(long userId, String brokerOrderId) {
		for (JsonNode order : orderBookNodes(userId)) {
			if (brokerOrderId != null && brokerOrderId.equals(BrokerJson.text(order.path(Kite.ORDER_ID)))) {
				return Optional.of(report(order));
			}
		}
		return Optional.empty();
	}

	/** Every order in today's Kite order book, in our terms. */
	List<BrokerOrderReport> orderBook(long userId) {
		List<BrokerOrderReport> reports = new ArrayList<>();
		for (JsonNode order : orderBookNodes(userId)) {
			reports.add(report(order));
		}
		return reports;
	}

	// ---------------------------------------------------------------- mapping

	/** Kite's order status to ours. Anything not final is OPEN: it is still at the exchange or on its way. */
	static OrderStatus status(String kiteStatus) {
		String s = kiteStatus == null ? "" : kiteStatus.trim().toUpperCase(Locale.ROOT);
		return switch (s) {
			case "COMPLETE" -> OrderStatus.FILLED;
			case "CANCELLED", "CANCELLED AMO" -> OrderStatus.CANCELLED;
			case "REJECTED" -> OrderStatus.REJECTED;
			default -> OrderStatus.OPEN; // OPEN, TRIGGER PENDING, VALIDATION PENDING, MODIFY PENDING, ...
		};
	}

	static BrokerOrderReport report(JsonNode order) {
		String kiteStatus = BrokerJson.text(order.path(Kite.STATUS));
		OrderStatus status = status(kiteStatus);
		JsonNode filled = order.path("filled_quantity");
		return new BrokerOrderReport(
				BrokerJson.text(order.path(Kite.ORDER_ID)),
				BrokerJson.text(order.path(Kite.TAG)),
				status,
				status == OrderStatus.FILLED ? BrokerJson.positive(order.path("average_price")) : null,
				kiteStatus,
				BrokerJson.text(order.path("status_message")),
				filled.isNumber() ? Integer.valueOf(filled.asInt()) : null,
				BrokerJson.positive(order.path(Kite.PRICE)),
				BrokerJson.positive(order.path(Kite.TRIGGER_PRICE)),
				triggered(order, kiteStatus));
	}

	/** A stop order stands at TRIGGER PENDING until its trigger is reached, then at OPEN, waiting at its limit. */
	private static boolean triggered(JsonNode order, String kiteStatus) {
		return Kite.OPEN.equalsIgnoreCase(kiteStatus) && BrokerJson.positive(order.path(Kite.TRIGGER_PRICE)) != null;
	}

	/** Kite's variety in the URL: regular, amo, iceberg. */
	static String path(Variety variety) {
		return variety.name().toLowerCase(Locale.ROOT);
	}

	/**
	 * An AMO is cancelled as amo while it waits for the session, and as regular once it has reached
	 * the exchange (its status is then no longer AMO REQ RECEIVED).
	 */
	static String cancelPath(CancelRequest request) {
		if (request.variety() == Variety.AMO && request.brokerStatus() != null
				&& !Kite.AMO_RECEIVED.equalsIgnoreCase(request.brokerStatus().trim())) {
			return path(Variety.REGULAR);
		}
		return path(request.variety());
	}

	private MultiValueMap<String, String> form(OrderRequest request) {
		InstrumentName name = ZerodhaRules.name(request.instrument());
		Exchange exchange = name.exchange();
		OrderOptions options = request.options();
		if (request.tag() == null || !TAG.matcher(request.tag()).matches()) {
			throw new IllegalArgumentException("the tag must be 1-20 letters and digits.");
		}
		if (request.quantity() < 1) {
			throw new IllegalArgumentException("the quantity must be at least 1.");
		}
		ZerodhaRules.check(exchange, request.type(), options, request.quantity());
		ExchangeRules.checkStopMarket(request.instrument(), request.type());
		if (options.variety() == Variety.ICEBERG && exchange.isEquity() && request.limitPrice() != null) {
			BigDecimal value = request.limitPrice().multiply(BigDecimal.valueOf(request.quantity()));
			if (value.compareTo(ZerodhaRules.ICEBERG_MIN_EQUITY_VALUE) < 0) {
				throw new IllegalArgumentException("an equity iceberg order is worth at least Rs 1,00,000; this one is Rs "
						+ value.setScale(2, RoundingMode.HALF_UP).toPlainString() + ".");
			}
		}
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add(Kite.EXCHANGE, exchange.name());
		form.add(Kite.TRADINGSYMBOL, name.symbol());
		form.add(Kite.TRANSACTION_TYPE, request.side().name());
		form.add(Kite.QUANTITY, Integer.toString(request.quantity()));
		form.add(Kite.PRODUCT, options.product().name());
		form.add("validity", options.validity().name());
		if (options.validity() == Validity.TTL) {
			form.add("validity_ttl", Integer.toString(options.validityMinutes()));
		}
		if (options.disclosedQuantity() != null) {
			form.add("disclosed_quantity", Integer.toString(options.disclosedQuantity()));
		}
		if (options.variety() == Variety.ICEBERG) {
			int legs = options.icebergLegs();
			form.add("iceberg_legs", Integer.toString(legs));
			form.add("iceberg_quantity", Integer.toString((request.quantity() + legs - 1) / legs));
		}
		form.add(Kite.TAG, request.tag());
		prices(form, request.type(), request.limitPrice(), request.triggerPrice(), true);
		return form;
	}

	/** The order type with the prices it carries; market protection on a new MARKET or SL-M order. */
	private void prices(MultiValueMap<String, String> form, OrderType type, BigDecimal limit, BigDecimal trigger,
			boolean protect) {
		form.add(Kite.ORDER_TYPE, Kite.orderType(type));
		switch (type) {
			case MARKET -> {
				if (protect) {
					form.add("market_protection", marketProtection);
				}
			}
			case LIMIT -> form.add(Kite.PRICE, BrokerJson.price(limit, "a limit order needs a price."));
			case SL -> {
				form.add(Kite.PRICE, BrokerJson.price(limit, "a stop-loss limit order needs a price."));
				form.add(Kite.TRIGGER_PRICE, BrokerJson.price(trigger, "a stop order needs a trigger price."));
			}
			case SL_M -> {
				form.add(Kite.TRIGGER_PRICE, BrokerJson.price(trigger, "a stop order needs a trigger price."));
				if (protect) {
					form.add("market_protection", marketProtection);
				}
			}
		}
	}

	private List<JsonNode> orderBookNodes(long userId) {
		JsonNode data = calls.read(userId, BrokerRequest.get("/orders"), "order book");
		if (!data.isArray()) {
			throw new BrokerReadException("Kite's order book is not a list");
		}
		List<JsonNode> orders = new ArrayList<>();
		data.forEach(orders::add);
		return orders;
	}

	private static boolean hasTag(JsonNode order, String tag) {
		if (tag.equals(BrokerJson.text(order.path(Kite.TAG)))) {
			return true;
		}
		for (JsonNode t : order.path("tags")) {
			if (tag.equals(BrokerJson.text(t))) {
				return true;
			}
		}
		return false;
	}
}
