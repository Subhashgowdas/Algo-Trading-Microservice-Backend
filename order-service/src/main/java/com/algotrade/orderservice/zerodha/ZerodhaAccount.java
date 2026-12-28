package com.algotrade.orderservice.zerodha;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.http.BrokerCalls;
import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.http.BrokerRequest;
import com.algotrade.orderservice.broker.model.BasketMargin;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.BrokerHolding;
import com.algotrade.orderservice.broker.model.BrokerPosition;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.port.BrokerAccount;
import com.algotrade.orderservice.cache.TtlCache;
import com.algotrade.orderservice.instruments.Exchange;

/**
 * The trader's Zerodha account through Kite:
 * <ul>
 *   <li>Funds: {@code GET /user/margins/equity} (MCX: {@code commodity}), the segment's {@code net}:
 *       what is free after everything already used. Kept for {@link #FUNDS_FOR}.</li>
 *   <li>Positions and holdings: kept for {@link #PORTFOLIO_FOR} (the screen polls them).</li>
 *   <li>One order's margin: {@code POST /margins/orders}, kept for {@link #MARGIN_FOR} (the ticket asks as
 *       the trader types).</li>
 *   <li>Basket margin: {@code POST /margins/basket}, never kept.</li>
 * </ul>
 * No session, or one Kite refuses: NOT_LOGGED_IN. Anything else that is not a clear answer:
 * UNAVAILABLE. Never a made-up number. Everything kept is kept per user, and read once however many
 * ask at the same time.
 */
final class ZerodhaAccount implements BrokerAccount {

	static final Duration FUNDS_FOR = Duration.ofSeconds(2);
	static final Duration PORTFOLIO_FOR = Duration.ofSeconds(3);
	static final Duration MARGIN_FOR = Duration.ofSeconds(2);
	/** Users kept at once; more start the cache again (see {@link TtlCache#put}). */
	private static final int USERS = 1000;
	private static final String COMMODITY = "commodity";
	private static final String EQUITY = "equity";

	private record Segment(long userId, String name) {}

	private record Priced(long userId, MarginOrder order) {}

	private final BrokerCalls calls;
	private final TtlCache<Segment, BigDecimal> funds;
	private final TtlCache<Long, List<BrokerPosition>> positions;
	private final TtlCache<Long, List<BrokerHolding>> holdings;
	private final TtlCache<Priced, BigDecimal> margins;

	ZerodhaAccount(BrokerCalls calls, Clock clock) {
		this.calls = calls;
		this.funds = new TtlCache<>(FUNDS_FOR, 2 * USERS, clock);
		this.positions = new TtlCache<>(PORTFOLIO_FOR, USERS, clock);
		this.holdings = new TtlCache<>(PORTFOLIO_FOR, USERS, clock);
		this.margins = new TtlCache<>(MARGIN_FOR, 2 * USERS, clock);
	}

	@Override
	public BigDecimal availableFunds(long userId, String instrument) {
		String segment = instrument != null && instrument.startsWith(Exchange.MCX.name() + ":") ? COMMODITY : EQUITY;
		return funds.get(new Segment(userId, segment), this::readFunds);
	}

	private BigDecimal readFunds(Segment segment) {
		JsonNode net = calls.data(segment.userId(), BrokerRequest.get("/user/margins/" + segment.name()),
				segment.name() + " funds").path("net");
		if (!net.isNumber()) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha gave no " + segment.name() + " funds.");
		}
		return new BigDecimal(net.asString());
	}

	/** {@code GET /portfolio/positions}: the net positions of the day (open, carried, or closed today). */
	@Override
	public List<BrokerPosition> positions(long userId) {
		return positions.get(userId, this::readPositions);
	}

	private List<BrokerPosition> readPositions(long userId) {
		JsonNode net = calls.data(userId, BrokerRequest.get("/portfolio/positions"), "positions").path("net");
		List<BrokerPosition> found = new ArrayList<>();
		for (JsonNode p : net) {
			Product product = product(BrokerJson.text(p.path(Kite.PRODUCT)));
			String instrument = Kite.instrument(p);
			if (product == null || instrument == null) {
				continue; // a product AlgoTrade does not trade (cover, bracket)
			}
			found.add(new BrokerPosition(instrument, product, p.path(Kite.QUANTITY).asInt(),
					BrokerJson.number(p.path("average_price")), BrokerJson.number(p.path("last_price")), BrokerJson.number(p.path("pnl")),
					p.path("overnight_quantity").asInt() != 0,
					p.path("multiplier").isNumber() ? BrokerJson.number(p.path("multiplier")) : BigDecimal.ONE));
		}
		return List.copyOf(found);
	}

	/**
	 * {@code POST /margins/orders}: what one order needs, "considering the existing positions and open orders"
	 * (Kite); its {@code total} is what the order blocks, to compare with the free funds.
	 */
	@Override
	public Optional<BigDecimal> requiredMargin(long userId, MarginOrder order) {
		return Optional.of(margins.get(new Priced(userId, order), this::readMargin));
	}

	private BigDecimal readMargin(Priced priced) {
		List<Map<String, Object>> body = List.of(kiteOrder(priced.order()));
		JsonNode data = calls.data(priced.userId(), BrokerRequest.json(HttpMethod.POST, "/margins/orders", body),
				"order margin");
		BigDecimal total = data.isArray() && !data.isEmpty() ? BrokerJson.number(data.get(0).path("total")) : null;
		if (total == null || total.signum() < 0) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha's order margin could not be read.");
		}
		return total;
	}

	/**
	 * {@code POST /margins/basket?consider_positions=true&mode=compact}: the orders priced together,
	 * with the open positions counted (a new leg that hedges one needs less). {@code initial} is
	 * without the hedge benefit, {@code final} with it.
	 */
	@Override
	public Optional<BasketMargin> basketMargin(long userId, List<MarginOrder> orders) {
		if (orders.isEmpty()) {
			return Optional.of(new BasketMargin(BigDecimal.ZERO, BigDecimal.ZERO, List.of()));
		}
		List<Map<String, Object>> body = new ArrayList<>();
		for (MarginOrder o : orders) {
			body.add(kiteOrder(o));
		}
		JsonNode data = calls.data(userId,
				BrokerRequest.json(HttpMethod.POST, "/margins/basket?consider_positions=true&mode=compact", body),
				"basket margin");
		BigDecimal separate = BrokerJson.number(data.path("initial").path("total"));
		BigDecimal combined = BrokerJson.number(data.path("final").path("total"));
		if (separate == null || combined == null) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha's basket margin could not be read.");
		}
		List<BigDecimal> each = new ArrayList<>();
		for (JsonNode o : data.path("orders")) {
			BigDecimal total = BrokerJson.number(o.path("total"));
			each.add(total == null ? BigDecimal.ZERO : total);
		}
		return Optional.of(new BasketMargin(separate, combined, List.copyOf(each)));
	}

	/** {@code GET /portfolio/holdings}: shares in the demat account, and those bought awaiting delivery. */
	@Override
	public List<BrokerHolding> holdings(long userId) {
		return holdings.get(userId, this::readHoldings);
	}

	private List<BrokerHolding> readHoldings(long userId) {
		JsonNode data = calls.data(userId, BrokerRequest.get("/portfolio/holdings"), "holdings");
		List<BrokerHolding> found = new ArrayList<>();
		for (JsonNode h : data) {
			String instrument = Kite.instrument(h);
			if (instrument == null) {
				continue;
			}
			found.add(new BrokerHolding(instrument, h.path(Kite.QUANTITY).asInt(), h.path("t1_quantity").asInt(),
					BrokerJson.number(h.path("average_price")), BrokerJson.number(h.path("last_price")), BrokerJson.number(h.path("pnl")),
					BrokerJson.number(h.path("day_change_percentage"))));
		}
		return List.copyOf(found);
	}

	/** One order as Kite's margin calculators take it. */
	private static Map<String, Object> kiteOrder(MarginOrder o) {
		int colon = o.instrument().indexOf(':');
		if (colon <= 0) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "Not an instrument: " + o.instrument());
		}
		Map<String, Object> order = new LinkedHashMap<>();
		order.put(Kite.EXCHANGE, o.instrument().substring(0, colon));
		order.put(Kite.TRADINGSYMBOL, o.instrument().substring(colon + 1));
		order.put(Kite.TRANSACTION_TYPE, o.side().name());
		order.put("variety", "regular");
		order.put(Kite.PRODUCT, o.product().name());
		order.put(Kite.ORDER_TYPE, Kite.orderType(o.type()));
		order.put(Kite.QUANTITY, o.quantity());
		order.put(Kite.PRICE, o.price() == null ? 0 : o.price());
		order.put(Kite.TRIGGER_PRICE, o.triggerPrice() == null ? 0 : o.triggerPrice());
		return order;
	}

	static Product product(String kite) {
		if (kite == null) {
			return null;
		}
		try {
			return Product.valueOf(kite.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			return null;
		}
	}
}
