package com.algotrade.orderservice.broker.zerodha;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import com.algotrade.orderservice.broker.BrokerAdapter;
import com.algotrade.orderservice.broker.BrokerCapabilities;
import com.algotrade.orderservice.broker.BrokerOrderReport;
import com.algotrade.orderservice.broker.ErrorCategory;
import com.algotrade.orderservice.broker.OrderRequest;
import com.algotrade.orderservice.broker.SendResult;
import com.algotrade.orderservice.broker.zerodha.KiteClient.Reply;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.orderservice.trading.OrderType;

import tools.jackson.databind.JsonNode;

/**
 * Zerodha through Kite Connect v3: regular orders, placed, cancelled and found again by our tag.
 * <p>
 * How Kite's answers map (kite.trade/docs/connect/v3/exceptions):
 * <table>
 * <tr><th>Kite</th><th>Result</th></tr>
 * <tr><td>success with an order_id</td><td>Accepted</td></tr>
 * <tr><td>TokenException (403)</td><td>Rejected SESSION_EXPIRED: log in to Zerodha again</td></tr>
 * <tr><td>InputException, OrderException, MarginException, PermissionException, UserException, any other 4xx</td>
 * <td>Rejected REJECTED_BY_BROKER, with Kite's message</td></tr>
 * <tr><td>429</td><td>Rejected RATE_LIMITED</td></tr>
 * <tr><td>NetworkException, GeneralException, DataException, any 5xx, timeout, reset, unreadable answer</td>
 * <td>Unknown: it may have gone through; the order manager looks it up by tag</td></tr>
 * </table>
 * Order updates are not pushed yet (Kite's WebSocket order stream comes with the gateway); until
 * then the reconciler reads them with {@link #findByTag}.
 */
public class ZerodhaBroker implements BrokerAdapter {

	public static final String CODE = "ZERODHA";

	private static final Logger log = LoggerFactory.getLogger(ZerodhaBroker.class);
	private static final Set<String> EXCHANGES = Set.of("NSE", "BSE", "NFO", "BFO", "CDS", "BCD", "MCX");
	private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9&_.\\-]{1,40}");
	/** Kite: a tag is at most 20 alphanumeric characters. */
	private static final Pattern TAG = Pattern.compile("[A-Za-z0-9]{1,20}");
	private static final Pattern ORDER_ID = Pattern.compile("[0-9]{1,30}");
	private static final Set<String> REFUSALS = Set.of("InputException", "OrderException", "MarginException",
			"PermissionException", "UserException");
	private static final Set<String> NO_ANSWER = Set.of("NetworkException", "GeneralException", "DataException");

	private final KiteClient kite;
	private final KiteSessions sessions;
	private final ZerodhaProperties properties;

	public ZerodhaBroker(ZerodhaProperties properties, KiteSessions sessions) {
		this.kite = new KiteClient(properties);
		this.sessions = sessions;
		this.properties = properties;
	}

	@Override
	public String code() {
		return CODE;
	}

	@Override
	public BrokerCapabilities capabilities() {
		return new BrokerCapabilities(EnumSet.of(OrderType.MARKET, OrderType.LIMIT, OrderType.SL_M), false);
	}

	@Override
	public SendResult place(OrderRequest request) {
		MultiValueMap<String, String> form;
		try {
			form = form(request);
		} catch (IllegalArgumentException e) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Not sent: " + e.getMessage());
		}
		Optional<KiteSession> session;
		try {
			session = sessions.find(request.userId());
		} catch (RuntimeException e) {
			return sessionUnreadable(e);
		}
		if (session.isEmpty()) {
			return notLoggedIn();
		}
		Reply reply = kite.post(session.get(), "/orders/regular", form);
		if (reply instanceof Reply.Ok ok) {
			String orderId = KiteClient.text(ok.data().path("order_id"));
			return orderId == null || orderId.isBlank()
					? new SendResult.Unknown("Kite said success without an order id")
					: new SendResult.Accepted(orderId);
		}
		return failure(reply, request.userId(), "place " + request.tag());
	}

	@Override
	public SendResult cancel(long userId, String brokerOrderId) {
		if (brokerOrderId == null || !ORDER_ID.matcher(brokerOrderId).matches()) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Not a Zerodha order id: " + brokerOrderId);
		}
		Optional<KiteSession> session;
		try {
			session = sessions.find(userId);
		} catch (RuntimeException e) {
			return sessionUnreadable(e);
		}
		if (session.isEmpty()) {
			return notLoggedIn();
		}
		Reply reply = kite.delete(session.get(), "/orders/regular/" + brokerOrderId);
		if (reply instanceof Reply.Ok) {
			return new SendResult.Accepted(brokerOrderId);
		}
		return failure(reply, userId, "cancel " + brokerOrderId);
	}

	/** Today's orders from Kite's order book whose tag is ours; the latest if (oddly) more than one. */
	@Override
	public Optional<BrokerOrderReport> findByTag(long userId, String tag) {
		BrokerOrderReport found = null;
		for (JsonNode order : orderBookNodes(userId)) {
			if (hasTag(order, tag)) {
				BrokerOrderReport r = report(order);
				found = new BrokerOrderReport(r.brokerOrderId(), tag, r.status(), r.fillPrice(), r.brokerStatus(),
						r.message(), r.filledQuantity());
			}
		}
		return Optional.ofNullable(found);
	}

	/** Every order in today's Kite order book, in our terms. */
	public List<BrokerOrderReport> orderBook(long userId) {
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
		String kiteStatus = KiteClient.text(order.path("status"));
		OrderStatus status = status(kiteStatus);
		BigDecimal average = decimal(order.path("average_price"));
		JsonNode filled = order.path("filled_quantity");
		return new BrokerOrderReport(
				KiteClient.text(order.path("order_id")),
				KiteClient.text(order.path("tag")),
				status,
				status == OrderStatus.FILLED ? average : null,
				kiteStatus,
				KiteClient.text(order.path("status_message")),
				filled.isNumber() ? Integer.valueOf(filled.asInt()) : null);
	}

	private MultiValueMap<String, String> form(OrderRequest request) {
		String instrument = request.instrument() == null ? "" : request.instrument();
		int colon = instrument.indexOf(':');
		String exchange = colon < 0 ? "" : instrument.substring(0, colon);
		String symbol = colon < 0 ? "" : instrument.substring(colon + 1);
		if (!EXCHANGES.contains(exchange) || !SYMBOL.matcher(symbol).matches()) {
			throw new IllegalArgumentException("Zerodha does not trade " + instrument + ".");
		}
		if (request.tag() == null || !TAG.matcher(request.tag()).matches()) {
			throw new IllegalArgumentException("the tag must be 1-20 letters and digits.");
		}
		if (request.quantity() < 1) {
			throw new IllegalArgumentException("the quantity must be at least 1.");
		}
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("exchange", exchange);
		form.add("tradingsymbol", symbol);
		form.add("transaction_type", request.side().name());
		form.add("quantity", Integer.toString(request.quantity()));
		form.add("product", properties.product());
		form.add("validity", "DAY");
		form.add("tag", request.tag());
		switch (request.type()) {
			case MARKET -> {
				form.add("order_type", "MARKET");
				form.add("market_protection", properties.marketProtection());
			}
			case LIMIT -> {
				form.add("order_type", "LIMIT");
				form.add("price", price(request.limitPrice(), "a limit order needs a price."));
			}
			case SL_M -> {
				form.add("order_type", "SL-M");
				form.add("trigger_price", price(request.triggerPrice(), "a stop order needs a trigger price."));
				form.add("market_protection", properties.marketProtection());
			}
		}
		return form;
	}

	private static String price(BigDecimal price, String missing) {
		if (price == null || price.signum() <= 0) {
			throw new IllegalArgumentException(missing);
		}
		return price.stripTrailingZeros().toPlainString();
	}

	private SendResult failure(Reply reply, long userId, String what) {
		if (reply instanceof Reply.NoAnswer none) {
			log.warn("Kite {}: no answer ({}); it may have gone through", what, none.detail());
			return new SendResult.Unknown(none.detail());
		}
		Reply.Failed failed = (Reply.Failed) reply;
		String type = failed.errorType();
		if (failed.httpStatus() == 429) {
			log.error("Kite {}: rate limited (429)", what);
			return new SendResult.Rejected(ErrorCategory.RATE_LIMITED, "Zerodha says too many requests: " + failed.message());
		}
		if (failed.httpStatus() >= 500 || (type != null && NO_ANSWER.contains(type))) {
			log.warn("Kite {}: {} {} ({}); it may have gone through", what, failed.httpStatus(), type, failed.message());
			return new SendResult.Unknown("Zerodha: " + failed.message());
		}
		if ("TokenException".equals(type)) {
			sessions.forget(userId);
			return new SendResult.Rejected(ErrorCategory.SESSION_EXPIRED,
					"The Zerodha login has expired: log in to Zerodha again.");
		}
		if ((type != null && REFUSALS.contains(type)) || failed.httpStatus() >= 400) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, failed.message());
		}
		log.warn("Kite {}: unexpected answer {} {} ({})", what, failed.httpStatus(), type, failed.message());
		return new SendResult.Unknown("Zerodha: " + failed.message());
	}

	private static SendResult sessionUnreadable(RuntimeException e) {
		log.error("Zerodha session could not be read; nothing sent: {}", e.getMessage());
		return new SendResult.Rejected(ErrorCategory.BROKER_DOWN,
				"Not sent: the Zerodha session could not be read (" + e.getMessage() + ").");
	}

	private static SendResult notLoggedIn() {
		return new SendResult.Rejected(ErrorCategory.SESSION_EXPIRED, "Not logged in to Zerodha today: log in first.");
	}

	private List<JsonNode> orderBookNodes(long userId) {
		KiteSession session = sessions.find(userId)
				.orElseThrow(() -> new KiteException("not logged in to Zerodha today"));
		Reply reply = kite.get(session, "/orders");
		if (reply instanceof Reply.Failed f && "TokenException".equals(f.errorType())) {
			sessions.forget(userId);
		}
		if (reply instanceof Reply.Ok ok) {
			if (!ok.data().isArray()) {
				throw new KiteException("Kite's order book is not a list");
			}
			List<JsonNode> orders = new ArrayList<>();
			ok.data().forEach(orders::add);
			return orders;
		}
		throw new KiteException(reply instanceof Reply.Failed f
				? "order book: HTTP " + f.httpStatus() + " " + f.errorType() + " " + f.message()
				: "order book: " + ((Reply.NoAnswer) reply).detail());
	}

	private static boolean hasTag(JsonNode order, String tag) {
		if (tag.equals(KiteClient.text(order.path("tag")))) {
			return true;
		}
		for (JsonNode t : order.path("tags")) {
			if (tag.equals(KiteClient.text(t))) {
				return true;
			}
		}
		return false;
	}

	private static BigDecimal decimal(JsonNode node) {
		String text = KiteClient.text(node);
		if (text == null || text.isBlank()) {
			return null;
		}
		try {
			BigDecimal value = new BigDecimal(text);
			return value.signum() > 0 ? value : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}
}
