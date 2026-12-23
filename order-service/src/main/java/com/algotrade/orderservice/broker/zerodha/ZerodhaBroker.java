package com.algotrade.orderservice.broker.zerodha;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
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
import com.algotrade.orderservice.broker.CancelRequest;
import com.algotrade.orderservice.broker.ModifyRequest;
import com.algotrade.orderservice.broker.ConvertRequest;
import com.algotrade.orderservice.broker.ErrorCategory;
import com.algotrade.orderservice.broker.GttBroker;
import com.algotrade.orderservice.broker.GttReport;
import com.algotrade.orderservice.broker.GttRequest;
import com.algotrade.orderservice.broker.OrderOptions;
import com.algotrade.orderservice.broker.OrderRequest;
import com.algotrade.orderservice.broker.Product;
import com.algotrade.orderservice.broker.SendResult;
import com.algotrade.orderservice.broker.Validity;
import com.algotrade.orderservice.broker.Variety;
import com.algotrade.orderservice.broker.zerodha.KiteClient.Reply;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.orderservice.trading.OrderType;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Zerodha through Kite Connect v3: orders of every variety (regular, amo, co, iceberg, auction),
 * type (MARKET, LIMIT, SL, SL-M), product (CNC, MIS, NRML, MTF) and validity (DAY, IOC, TTL),
 * placed, cancelled and found again by our tag.
 * <p>
 * Zerodha's rules checked before anything is sent (kite.trade/docs/connect/v3/orders):
 * <ul>
 *   <li>CNC and MTF are equity products (NSE, BSE); NRML is for F&amp;O, currency and commodity</li>
 *   <li>LIMIT and SL carry a price; SL and SL-M a trigger price; MARKET and SL-M carry market protection</li>
 *   <li>TTL carries its minutes; iceberg 2-50 legs (each leg: quantity / legs, rounded up); auction its number</li>
 *   <li>disclosed quantity: equity only, and at most the quantity</li>
 *   <li>a cover order (co) is MARKET or LIMIT with a trigger price for its stop leg, as MIS</li>
 *   <li>a tag is at most 20 letters and digits</li>
 * </ul>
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
public class ZerodhaBroker implements BrokerAdapter, GttBroker {

	public static final String CODE = "ZERODHA";

	private static final Logger log = LoggerFactory.getLogger(ZerodhaBroker.class);
	private static final Set<String> EXCHANGES = Set.of("NSE", "BSE", "NFO", "BFO", "CDS", "BCD", "MCX");
	private static final Set<String> EQUITY = Set.of("NSE", "BSE");
	/** Where Zerodha offers iceberg orders (not MCX or BCD). */
	private static final Set<String> ICEBERG_EXCHANGES = Set.of("NSE", "BSE", "NFO", "BFO", "CDS");
	/** An equity iceberg order is worth at least this (F&O: 5 lots, which Zerodha checks itself). */
	private static final BigDecimal ICEBERG_MIN_EQUITY_VALUE = new BigDecimal("100000");
	private static final int MIN_LEGS = 2;
	private static final int MAX_LEGS = 50;
	/** The longest TTL we send: a trading day is 375 minutes. */
	private static final int MAX_TTL_MINUTES = 375;
	private static final Pattern AUCTION_NUMBER = Pattern.compile("[0-9]{1,10}");
	private static final BrokerCapabilities CAPABILITIES = new BrokerCapabilities(EnumSet.allOf(OrderType.class),
			EnumSet.allOf(Variety.class), EnumSet.allOf(Product.class), EnumSet.allOf(Validity.class), false);
	private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9&_.\\-]{1,40}");
	/** Kite: a tag is at most 20 alphanumeric characters. */
	private static final Pattern TAG = Pattern.compile("[A-Za-z0-9]{1,20}");
	private static final Pattern ORDER_ID = Pattern.compile("[0-9]{1,30}");
	private static final Set<String> REFUSALS = Set.of("InputException", "OrderException", "MarginException",
			"PermissionException", "UserException");
	private static final Set<String> NO_ANSWER = Set.of("NetworkException", "GeneralException", "DataException");
	private static final Pattern GTT_ID = Pattern.compile("[0-9]{1,20}");
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final DateTimeFormatter KITE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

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
		return CAPABILITIES;
	}

	/** Equity: the configured product (CNC unless set otherwise). Derivatives, currency and commodity: NRML. */
	@Override
	public Product defaultProduct(String instrument) {
		return EQUITY.contains(exchangeOf(instrument)) ? Product.valueOf(properties.product()) : Product.NRML;
	}

	@Override
	public Optional<String> refusal(String instrument, OrderType type, OrderOptions options) {
		try {
			String exchange = exchangeOf(instrument);
			if (!EXCHANGES.contains(exchange)) {
				throw new IllegalArgumentException("Zerodha does not trade " + instrument + ".");
			}
			checkOptions(exchange, type, options, Integer.MAX_VALUE);
			return Optional.empty();
		} catch (IllegalArgumentException e) {
			return Optional.of("Zerodha would refuse it: " + e.getMessage());
		}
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
		Reply reply = kite.post(session.get(), "/orders/" + path(request.options().variety()), form);
		if (reply instanceof Reply.Ok ok) {
			String orderId = KiteClient.text(ok.data().path("order_id"));
			return orderId == null || orderId.isBlank()
					? new SendResult.Unknown("Kite said success without an order id")
					: new SendResult.Accepted(orderId);
		}
		return failure(reply, request.userId(), "place " + request.tag());
	}

	@Override
	public SendResult cancel(CancelRequest request) {
		long userId = request.userId();
		String brokerOrderId = request.brokerOrderId();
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
		Reply reply = kite.delete(session.get(), "/orders/" + cancelPath(request) + "/" + brokerOrderId);
		if (reply instanceof Reply.Ok) {
			return new SendResult.Accepted(brokerOrderId);
		}
		return failure(reply, userId, "cancel " + brokerOrderId);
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
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Not a Zerodha order id: " + brokerOrderId);
		}
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		try {
			if (request.variety() == Variety.ICEBERG || request.variety() == Variety.AUCTION) {
				throw new IllegalArgumentException("an " + request.variety().name().toLowerCase(Locale.ROOT)
						+ " order is changed by cancelling it and placing it again.");
			}
			if (request.quantity() < 1) {
				throw new IllegalArgumentException("the quantity must be at least 1.");
			}
			form.add("quantity", Integer.toString(request.quantity()));
			switch (request.type()) {
				case MARKET -> form.add("order_type", "MARKET");
				case LIMIT -> {
					form.add("order_type", "LIMIT");
					form.add("price", price(request.limitPrice(), "a limit order needs a price."));
				}
				case SL -> {
					form.add("order_type", "SL");
					form.add("price", price(request.limitPrice(), "a stop-loss limit order needs a price."));
					form.add("trigger_price", price(request.triggerPrice(), "a stop order needs a trigger price."));
				}
				case SL_M -> {
					form.add("order_type", "SL-M");
					form.add("trigger_price", price(request.triggerPrice(), "a stop order needs a trigger price."));
				}
			}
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
		String variety = cancelPath(new CancelRequest(request.userId(), brokerOrderId, request.variety(),
				request.brokerStatus()));
		Reply reply = kite.put(session.get(), "/orders/" + variety + "/" + brokerOrderId, form);
		if (reply instanceof Reply.Ok) {
			return new SendResult.Accepted(brokerOrderId);
		}
		return failure(reply, request.userId(), "modify " + brokerOrderId);
	}

	/** Today's orders from Kite's order book whose tag is ours; the latest if (oddly) more than one. */
	@Override
	public Optional<BrokerOrderReport> findByTag(long userId, String tag) {
		BrokerOrderReport found = null;
		for (JsonNode order : orderBookNodes(userId)) {
			if (hasTag(order, tag)) {
				BrokerOrderReport r = report(order);
				found = new BrokerOrderReport(r.brokerOrderId(), tag, r.status(), r.fillPrice(), r.brokerStatus(),
						r.message(), r.filledQuantity(), r.limitPrice(), r.triggerPrice());
			}
		}
		return Optional.ofNullable(found);
	}

	/** Today's order with Kite's own id (an order a GTT placed carries no tag). */
	@Override
	public Optional<BrokerOrderReport> findByBrokerOrderId(long userId, String brokerOrderId) {
		for (JsonNode order : orderBookNodes(userId)) {
			if (brokerOrderId != null && brokerOrderId.equals(KiteClient.text(order.path("order_id")))) {
				return Optional.of(report(order));
			}
		}
		return Optional.empty();
	}

	// ---------------------------------------------------------------- converting positions

	/**
	 * PUT /portfolio/positions with exchange, tradingsymbol, transaction_type (BUY: a long
	 * position), position_type (day or overnight), quantity, old_product and new_product.
	 */
	@Override
	public SendResult convert(ConvertRequest request) {
		String[] name;
		try {
			name = splitInstrument(request.instrument());
			checkOptions(name[0], OrderType.LIMIT, OrderOptions.regular(request.to()), request.quantity());
		} catch (IllegalArgumentException e) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Not sent: " + e.getMessage());
		}
		Optional<KiteSession> session = gttSession(request.userId());
		if (session == null) {
			return new SendResult.Rejected(ErrorCategory.BROKER_DOWN, "Not sent: the Zerodha session could not be read.");
		}
		if (session.isEmpty()) {
			return notLoggedIn();
		}
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("exchange", name[0]);
		form.add("tradingsymbol", name[1]);
		form.add("transaction_type", request.side().name());
		form.add("position_type", request.overnight() ? "overnight" : "day");
		form.add("quantity", String.valueOf(request.quantity()));
		form.add("old_product", request.from().name());
		form.add("new_product", request.to().name());
		Reply reply = kite.put(session.get(), "/portfolio/positions", form);
		if (reply instanceof Reply.Ok) {
			return new SendResult.Accepted(request.instrument());
		}
		return failure(reply, request.userId(), "convert " + request.instrument() + " to " + request.to());
	}

	/** GET /portfolio/positions: the net quantity in that product (0 when there is none). */
	@Override
	public Optional<Integer> positionQuantity(long userId, String instrument, Product product) {
		String[] name = splitInstrument(instrument);
		KiteSession session = sessions.find(userId)
				.orElseThrow(() -> new KiteException("not logged in to Zerodha today"));
		Reply reply = kite.get(session, "/portfolio/positions");
		if (!(reply instanceof Reply.Ok ok)) {
			throw new KiteException("positions: " + (reply instanceof Reply.Failed f ? "HTTP " + f.httpStatus() + " "
					+ f.message() : ((Reply.NoAnswer) reply).detail()));
		}
		int quantity = 0;
		for (JsonNode p : ok.data().path("net")) {
			if (name[0].equals(KiteClient.text(p.path("exchange")))
					&& name[1].equals(KiteClient.text(p.path("tradingsymbol")))
					&& product.name().equals(KiteClient.text(p.path("product")))) {
				quantity += p.path("quantity").asInt();
			}
		}
		return Optional.of(quantity);
	}

	// ---------------------------------------------------------------- GTT

	/**
	 * POST /gtt/triggers, form fields {@code type} (single or two-leg), {@code condition} and
	 * {@code orders} (JSON). Each leg is a LIMIT order; GTT legs can be nothing else.
	 */
	@Override
	public SendResult placeGtt(GttRequest request) {
		MultiValueMap<String, String> form;
		try {
			form = gttForm(request);
		} catch (IllegalArgumentException e) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Not sent: " + e.getMessage());
		}
		Optional<KiteSession> session = gttSession(request.userId());
		if (session == null) {
			return new SendResult.Rejected(ErrorCategory.BROKER_DOWN, "Not sent: the Zerodha session could not be read.");
		}
		if (session.isEmpty()) {
			return notLoggedIn();
		}
		Reply reply = kite.post(session.get(), "/gtt/triggers", form);
		if (reply instanceof Reply.Ok ok) {
			String id = KiteClient.text(ok.data().path("trigger_id"));
			return id == null || id.isBlank() ? new SendResult.Unknown("Kite said success without a GTT id")
					: new SendResult.Accepted(id);
		}
		return failure(reply, request.userId(), "place GTT on " + request.instrument());
	}

	/** PUT /gtt/triggers/:id with the whole GTT as it should be. */
	@Override
	public SendResult modifyGtt(String gttId, GttRequest request) {
		if (gttId == null || !GTT_ID.matcher(gttId).matches()) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Not a Zerodha GTT id: " + gttId);
		}
		MultiValueMap<String, String> form;
		try {
			form = gttForm(request);
		} catch (IllegalArgumentException e) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Not sent: " + e.getMessage());
		}
		Optional<KiteSession> session = gttSession(request.userId());
		if (session == null) {
			return new SendResult.Rejected(ErrorCategory.BROKER_DOWN, "Not sent: the Zerodha session could not be read.");
		}
		if (session.isEmpty()) {
			return notLoggedIn();
		}
		Reply reply = kite.put(session.get(), "/gtt/triggers/" + gttId, form);
		if (reply instanceof Reply.Ok) {
			return new SendResult.Accepted(gttId);
		}
		return failure(reply, request.userId(), "modify GTT " + gttId);
	}

	@Override
	public SendResult deleteGtt(long userId, String gttId) {
		if (gttId == null || !GTT_ID.matcher(gttId).matches()) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Not a Zerodha GTT id: " + gttId);
		}
		Optional<KiteSession> session = gttSession(userId);
		if (session == null) {
			return new SendResult.Rejected(ErrorCategory.BROKER_DOWN, "Not sent: the Zerodha session could not be read.");
		}
		if (session.isEmpty()) {
			return notLoggedIn();
		}
		Reply reply = kite.delete(session.get(), "/gtt/triggers/" + gttId);
		if (reply instanceof Reply.Ok) {
			return new SendResult.Accepted(gttId);
		}
		return failure(reply, userId, "delete GTT " + gttId);
	}

	/** GET /gtt/triggers/:id, which answers whatever the GTT's age or state. */
	@Override
	public Optional<GttReport> findGtt(long userId, String gttId) {
		if (gttId == null || !GTT_ID.matcher(gttId).matches()) {
			return Optional.empty();
		}
		KiteSession session = sessions.find(userId)
				.orElseThrow(() -> new KiteException("not logged in to Zerodha today"));
		Reply reply = kite.get(session, "/gtt/triggers/" + gttId);
		if (reply instanceof Reply.Ok ok) {
			return ok.data().isObject() ? Optional.of(gttReport(ok.data())) : Optional.empty();
		}
		if (reply instanceof Reply.Failed f) {
			if ("TokenException".equals(f.errorType())) {
				sessions.forget(userId);
			}
			if (f.httpStatus() == 404 || "InputException".equals(f.errorType())) {
				return Optional.empty();
			}
			throw new KiteException("GTT " + gttId + ": HTTP " + f.httpStatus() + " " + f.errorType() + " " + f.message());
		}
		throw new KiteException("GTT " + gttId + ": " + ((Reply.NoAnswer) reply).detail());
	}

	/** GET /gtt/triggers (active ones and the last 7 days'): an active one with these legs, made since then. */
	@Override
	public Optional<GttReport> findLike(GttRequest request, Instant since) {
		KiteSession session = sessions.find(request.userId())
				.orElseThrow(() -> new KiteException("not logged in to Zerodha today"));
		Reply reply = kite.get(session, "/gtt/triggers");
		if (!(reply instanceof Reply.Ok ok) || !ok.data().isArray()) {
			throw new KiteException("GTT list: " + (reply instanceof Reply.Failed f ? "HTTP " + f.httpStatus() + " "
					+ f.message() : reply instanceof Reply.NoAnswer n ? n.detail() : "not a list"));
		}
		String[] name = splitInstrument(request.instrument());
		GttReport found = null;
		for (JsonNode gtt : ok.data()) {
			JsonNode condition = gtt.path("condition");
			if (!name[0].equals(KiteClient.text(condition.path("exchange")))
					|| !name[1].equals(KiteClient.text(condition.path("tradingsymbol")))
					|| !"active".equals(KiteClient.text(gtt.path("status")))) {
				continue;
			}
			Instant created = kiteTime(KiteClient.text(gtt.path("created_at")));
			if (created != null && created.isBefore(since.minusSeconds(60))) {
				continue;
			}
			JsonNode orders = gtt.path("orders");
			JsonNode triggers = condition.path("trigger_values");
			if (orders.size() != request.legs().size() || triggers.size() != request.legs().size()) {
				continue;
			}
			boolean same = true;
			for (int i = 0; i < request.legs().size() && same; i++) {
				GttRequest.Leg leg = request.legs().get(i);
				JsonNode order = orders.get(i);
				same = equal(triggers.get(i), leg.trigger()) && equal(order.path("price"), leg.limit())
						&& order.path("quantity").asInt() == leg.quantity()
						&& leg.side().name().equals(KiteClient.text(order.path("transaction_type")));
			}
			if (same) {
				found = gttReport(gtt);
			}
		}
		return Optional.ofNullable(found);
	}

	private MultiValueMap<String, String> gttForm(GttRequest request) {
		String[] name = splitInstrument(request.instrument());
		if (request.lastPrice() == null || request.lastPrice().signum() <= 0) {
			throw new IllegalArgumentException("a GTT needs the last price.");
		}
		var condition = JSON.createObjectNode();
		condition.put("exchange", name[0]);
		condition.put("tradingsymbol", name[1]);
		var triggers = condition.putArray("trigger_values");
		var orders = JSON.createArrayNode();
		for (GttRequest.Leg leg : request.legs()) {
			if (leg.quantity() < 1) {
				throw new IllegalArgumentException("the quantity must be at least 1.");
			}
			if (leg.product() == Product.MIS) {
				throw new IllegalArgumentException("a GTT is for delivery or carry-forward products, not MIS.");
			}
			checkOptions(name[0], OrderType.LIMIT, OrderOptions.regular(leg.product()), leg.quantity());
			triggers.add(new BigDecimal(price(leg.trigger(), "a GTT leg needs its trigger.")));
			var order = orders.addObject();
			order.put("exchange", name[0]);
			order.put("tradingsymbol", name[1]);
			order.put("transaction_type", leg.side().name());
			order.put("quantity", leg.quantity());
			order.put("order_type", "LIMIT");
			order.put("product", leg.product().name());
			order.put("price", new BigDecimal(price(leg.limit(), "a GTT leg needs its limit price.")));
		}
		condition.put("last_price", new BigDecimal(price(request.lastPrice(), "a GTT needs the last price.")));
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("type", request.twoLeg() ? "two-leg" : "single");
		form.add("condition", JSON.writeValueAsString(condition));
		form.add("orders", JSON.writeValueAsString(orders));
		return form;
	}

	/** The session, empty without a login today, or null when it cannot be read. */
	private Optional<KiteSession> gttSession(long userId) {
		try {
			return sessions.find(userId);
		} catch (RuntimeException e) {
			log.error("Zerodha session could not be read; nothing sent: {}", e.getMessage());
			return null;
		}
	}

	static GttReport gttReport(JsonNode gtt) {
		String kiteStatus = KiteClient.text(gtt.path("status"));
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
			String orderId = KiteClient.text(orderResult.path("order_id"));
			if (orderId != null && orderId.isBlank()) {
				orderId = null;
			}
			boolean refused = fired && (orderId == null || "failed".equalsIgnoreCase(KiteClient.text(orderResult.path("status"))));
			legs.add(new GttReport.Leg(decimal(triggers.path(i)), decimal(order.path("price")), fired,
					refused ? null : orderId, refused, KiteClient.text(orderResult.path("rejection_reason"))));
		}
		return new GttReport(KiteClient.text(gtt.path("id")), status, kiteStatus, legs);
	}

	private static String[] splitInstrument(String instrument) {
		String text = instrument == null ? "" : instrument;
		int colon = text.indexOf(':');
		String exchange = colon < 0 ? "" : text.substring(0, colon);
		String symbol = colon < 0 ? "" : text.substring(colon + 1);
		if (!EXCHANGES.contains(exchange) || !SYMBOL.matcher(symbol).matches()) {
			throw new IllegalArgumentException("Zerodha does not trade " + instrument + ".");
		}
		return new String[] { exchange, symbol };
	}

	private static boolean equal(JsonNode node, BigDecimal value) {
		BigDecimal read = decimal(node);
		return read != null && value != null && read.compareTo(value) == 0;
	}

	private static Instant kiteTime(String text) {
		if (text == null) {
			return null;
		}
		try {
			return java.time.LocalDateTime.parse(text, KITE_TIME).atZone(IST).toInstant();
		} catch (java.time.format.DateTimeParseException e) {
			return null;
		}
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
				filled.isNumber() ? Integer.valueOf(filled.asInt()) : null,
				decimal(order.path("price")),
				decimal(order.path("trigger_price")));
	}

	/** Kite's variety in the URL: regular, amo, co, iceberg, auction. */
	static String path(Variety variety) {
		return variety.name().toLowerCase(Locale.ROOT);
	}

	/**
	 * An AMO is cancelled as amo while it waits for the session, and as regular once it has reached
	 * the exchange (its status is then no longer AMO REQ RECEIVED).
	 */
	static String cancelPath(CancelRequest request) {
		if (request.variety() == Variety.AMO && request.brokerStatus() != null
				&& !"AMO REQ RECEIVED".equalsIgnoreCase(request.brokerStatus().trim())) {
			return path(Variety.REGULAR);
		}
		return path(request.variety());
	}

	private static String exchangeOf(String instrument) {
		String text = instrument == null ? "" : instrument;
		int colon = text.indexOf(':');
		return colon < 0 ? "" : text.substring(0, colon);
	}

	/** Zerodha's rules for the choices; throws with the reason when one is broken. */
	private static void checkOptions(String exchange, OrderType type, OrderOptions o, int quantity) {
		boolean equity = EQUITY.contains(exchange);
		switch (o.product()) {
			case CNC, MTF -> {
				if (!equity) {
					throw new IllegalArgumentException(o.product() + " is for equity on NSE or BSE, not " + exchange + ".");
				}
			}
			case NRML -> {
				if (equity) {
					throw new IllegalArgumentException("NRML is for futures, options, currency and commodity, not " + exchange
							+ " equity.");
				}
			}
			case MIS -> {
				// intraday: every exchange
			}
		}
		if (o.validity() == Validity.TTL) {
			if (o.validityMinutes() == null || o.validityMinutes() < 1 || o.validityMinutes() > MAX_TTL_MINUTES) {
				throw new IllegalArgumentException("a TTL order needs its minutes, 1 to " + MAX_TTL_MINUTES + ".");
			}
		} else if (o.validityMinutes() != null) {
			throw new IllegalArgumentException("minutes go with TTL validity only.");
		}
		if (o.disclosedQuantity() != null) {
			if (!equity) {
				throw new IllegalArgumentException("a disclosed quantity is for equity only.");
			}
			if (o.disclosedQuantity() < 1 || o.disclosedQuantity() > quantity) {
				throw new IllegalArgumentException("the disclosed quantity must be between 1 and the quantity.");
			}
		}
		switch (o.variety()) {
			case ICEBERG -> {
				if (o.icebergLegs() == null || o.icebergLegs() < MIN_LEGS || o.icebergLegs() > MAX_LEGS) {
					throw new IllegalArgumentException("an iceberg order needs " + MIN_LEGS + " to " + MAX_LEGS + " legs.");
				}
				if (quantity < o.icebergLegs()) {
					throw new IllegalArgumentException("an iceberg order needs at least one unit per leg.");
				}
				if (type != OrderType.LIMIT && type != OrderType.SL) {
					throw new IllegalArgumentException("an iceberg order is LIMIT or SL (stop-loss limit), not MARKET or SL-M.");
				}
				if (!ICEBERG_EXCHANGES.contains(exchange)) {
					throw new IllegalArgumentException("iceberg orders are not offered on " + exchange + ".");
				}
			}
			case AUCTION -> {
				if (o.auctionNumber() == null || !AUCTION_NUMBER.matcher(o.auctionNumber()).matches()) {
					throw new IllegalArgumentException("an auction order needs the auction number.");
				}
			}
			case CO -> {
				if (type != OrderType.MARKET && type != OrderType.LIMIT) {
					throw new IllegalArgumentException("a cover order is MARKET or LIMIT.");
				}
				if (o.product() != Product.MIS) {
					throw new IllegalArgumentException("a cover order is intraday (MIS).");
				}
			}
			case AMO -> {
				if (o.validity() == Validity.TTL) {
					throw new IllegalArgumentException("minute (TTL) validity is not offered outside market hours: an"
							+ " after-market order is DAY or IOC.");
				}
			}
			case REGULAR -> {
				// no extra fields
			}
			case GTT -> throw new IllegalArgumentException("a GTT is a trigger kept at Zerodha, not an order: it is"
					+ " placed as a GTT.");
		}
		if (o.variety() != Variety.ICEBERG && o.icebergLegs() != null) {
			throw new IllegalArgumentException("legs go with iceberg orders only.");
		}
		if (o.variety() != Variety.AUCTION && o.auctionNumber() != null) {
			throw new IllegalArgumentException("an auction number goes with auction orders only.");
		}
	}

	private MultiValueMap<String, String> form(OrderRequest request) {
		String instrument = request.instrument() == null ? "" : request.instrument();
		int colon = instrument.indexOf(':');
		String exchange = colon < 0 ? "" : instrument.substring(0, colon);
		String symbol = colon < 0 ? "" : instrument.substring(colon + 1);
		OrderOptions options = request.options();
		if (!EXCHANGES.contains(exchange) || !SYMBOL.matcher(symbol).matches()) {
			throw new IllegalArgumentException("Zerodha does not trade " + instrument + ".");
		}
		if (request.tag() == null || !TAG.matcher(request.tag()).matches()) {
			throw new IllegalArgumentException("the tag must be 1-20 letters and digits.");
		}
		if (request.quantity() < 1) {
			throw new IllegalArgumentException("the quantity must be at least 1.");
		}
		checkOptions(exchange, request.type(), options, request.quantity());
		if (options.variety() == Variety.ICEBERG && EQUITY.contains(exchange) && request.limitPrice() != null) {
			BigDecimal value = request.limitPrice().multiply(BigDecimal.valueOf(request.quantity()));
			if (value.compareTo(ICEBERG_MIN_EQUITY_VALUE) < 0) {
				throw new IllegalArgumentException("an equity iceberg order is worth at least Rs 1,00,000; this one is Rs "
						+ value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + ".");
			}
		}
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("exchange", exchange);
		form.add("tradingsymbol", symbol);
		form.add("transaction_type", request.side().name());
		form.add("quantity", Integer.toString(request.quantity()));
		form.add("product", options.product().name());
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
		if (options.variety() == Variety.AUCTION) {
			form.add("auction_number", options.auctionNumber());
		}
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
			case SL -> {
				form.add("order_type", "SL");
				form.add("price", price(request.limitPrice(), "a stop-loss limit order needs a price."));
				form.add("trigger_price", price(request.triggerPrice(), "a stop order needs a trigger price."));
			}
			case SL_M -> {
				form.add("order_type", "SL-M");
				form.add("trigger_price", price(request.triggerPrice(), "a stop order needs a trigger price."));
				form.add("market_protection", properties.marketProtection());
			}
		}
		if (options.variety() == Variety.CO) {
			// The cover order's own stop leg: its trigger price is required.
			form.add("trigger_price", price(request.triggerPrice(), "a cover order needs the trigger price of its stop."));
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
