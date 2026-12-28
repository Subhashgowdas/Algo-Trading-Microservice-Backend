package com.algotrade.orderservice.fyers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
import com.algotrade.orderservice.trading.OrderType;

/**
 * The trader's Fyers account:
 * <ul>
 *   <li>Funds: {@code GET /funds}, the "Available Balance" of the segment (MCX: commodity).</li>
 *   <li>Positions and holdings: {@code GET /positions} and {@code /holdings}.</li>
 *   <li>Margin: {@code POST /multiorder/margin}, for one order or several placed together, counting the
 *       positions already open.</li>
 * </ul>
 * Each answer is kept for a moment per user and read once however many ask at the same time, so screens
 * never spend the user's Fyers limits. No session, or one Fyers refuses: NOT_LOGGED_IN. Anything else that
 * is not a clear answer: UNAVAILABLE. Never a made-up number.
 */
final class FyersAccount implements BrokerAccount {

	static final Duration FUNDS_FOR = Duration.ofSeconds(2);
	static final Duration PORTFOLIO_FOR = Duration.ofSeconds(3);
	static final Duration MARGIN_FOR = Duration.ofSeconds(2);
	/** Users kept at once; more start the cache again (see {@link TtlCache#put}). */
	private static final int USERS = 1000;
	/** The row of the funds answer that is "Available Balance". */
	private static final int AVAILABLE = 10;

	private record Funds(BigDecimal equity, BigDecimal commodity) {}

	private record Priced(long userId, List<MarginOrder> orders) {}

	private final BrokerCalls calls;
	private final FyersSymbols symbols;
	private final TtlCache<Long, Funds> funds;
	private final TtlCache<Long, List<BrokerPosition>> positions;
	private final TtlCache<Long, List<BrokerHolding>> holdings;
	private final TtlCache<Priced, BigDecimal> margins;

	FyersAccount(BrokerCalls calls, FyersSymbols symbols, Clock clock) {
		this.calls = calls;
		this.symbols = symbols;
		this.funds = new TtlCache<>(FUNDS_FOR, USERS, clock);
		this.positions = new TtlCache<>(PORTFOLIO_FOR, USERS, clock);
		this.holdings = new TtlCache<>(PORTFOLIO_FOR, USERS, clock);
		this.margins = new TtlCache<>(MARGIN_FOR, 2 * USERS, clock);
	}

	@Override
	public BigDecimal availableFunds(long userId, String instrument) {
		boolean commodity = Exchange.ofInstrument(instrument).filter(e -> e == Exchange.MCX).isPresent();
		Funds now = funds.get(userId, this::readFunds);
		BigDecimal free = commodity ? now.commodity() : now.equity();
		if (free == null) {
			throw new BrokerDataException(Reason.UNAVAILABLE,
					"Fyers gave no " + (commodity ? "commodity" : "equity") + " funds.");
		}
		return free;
	}

	private Funds readFunds(long userId) {
		for (JsonNode row : calls.data(userId, BrokerRequest.get("/funds"), "funds").path("fund_limit")) {
			if (row.path(Fyers.ID).asInt(0) == AVAILABLE) {
				return new Funds(BrokerJson.number(row.path("equityAmount")), BrokerJson.number(row.path("commodityAmount")));
			}
		}
		return new Funds(null, null);
	}

	@Override
	public List<BrokerPosition> positions(long userId) {
		return positions.get(userId, this::readPositions);
	}

	private List<BrokerPosition> readPositions(long userId) {
		List<BrokerPosition> found = new ArrayList<>();
		for (JsonNode p : calls.data(userId, BrokerRequest.get("/positions"), "positions").path("netPositions")) {
			Optional<Product> product = Fyers.product(BrokerJson.text(p.path(Fyers.PRODUCT_TYPE)));
			Optional<String> instrument = FyersSymbols.fromFyers(p);
			if (product.isEmpty() || instrument.isEmpty()) {
				continue; // a product AlgoTrade does not trade (cover, bracket)
			}
			found.add(new BrokerPosition(instrument.get(), product.get(), p.path("netQty").asInt(0),
					BrokerJson.number(p.path("netAvg")), BrokerJson.number(p.path("ltp")), BrokerJson.number(p.path("pl")),
					p.path("cfBuyQty").asInt(0) != 0 || p.path("cfSellQty").asInt(0) != 0,
					BrokerJson.positive(p.path("qtyMulti_com"))));
		}
		return List.copyOf(found);
	}

	@Override
	public List<BrokerHolding> holdings(long userId) {
		return holdings.get(userId, this::readHoldings);
	}

	/** What is left of each holding after today's sales; mutual funds are left out. */
	private List<BrokerHolding> readHoldings(long userId) {
		List<BrokerHolding> found = new ArrayList<>();
		for (JsonNode h : calls.data(userId, BrokerRequest.get("/holdings"), "holdings").path("holdings")) {
			FyersSymbols.fromFyers(h).ifPresent(instrument -> found.add(new BrokerHolding(instrument,
					h.path("remainingQuantity").asInt(h.path("quantity").asInt(0)), h.path("qty_t1").asInt(0),
					BrokerJson.number(h.path("costPrice")), BrokerJson.number(h.path("ltp")), BrokerJson.number(h.path("pl")),
					null)));
		}
		return List.copyOf(found);
	}

	@Override
	public Optional<BigDecimal> requiredMargin(long userId, MarginOrder order) {
		return Optional.of(margin(userId, List.of(order)));
	}

	/** Fyers prices the orders together; what each needs alone is asked one by one. */
	@Override
	public Optional<BasketMargin> basketMargin(long userId, List<MarginOrder> orders) {
		if (orders.isEmpty()) {
			return Optional.of(new BasketMargin(BigDecimal.ZERO, BigDecimal.ZERO, List.of()));
		}
		BigDecimal combined = margin(userId, List.copyOf(orders));
		List<BigDecimal> each = orders.size() == 1 ? List.of(combined)
				: orders.stream().map(order -> margin(userId, List.of(order))).toList();
		return Optional.of(new BasketMargin(each.stream().reduce(BigDecimal.ZERO, BigDecimal::add), combined, each));
	}

	private BigDecimal margin(long userId, List<MarginOrder> orders) {
		return margins.get(new Priced(userId, orders), this::readMargin);
	}

	/** {@code margin_total}: what the orders need beyond what is blocked already. */
	private BigDecimal readMargin(Priced priced) {
		Map<String, Object> body = Map.of("data", priced.orders().stream().map(this::order).toList());
		BigDecimal total = BrokerJson.number(calls.data(priced.userId(),
				BrokerRequest.json(HttpMethod.POST, "/multiorder/margin", body), "order margin").path("data").path("margin_total"));
		if (total == null) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "Fyers's order margin could not be read.");
		}
		return total.max(BigDecimal.ZERO);
	}

	private Map<String, Object> order(MarginOrder o) {
		boolean limited = o.type() == OrderType.LIMIT || o.type() == OrderType.SL;
		Map<String, Object> order = new LinkedHashMap<>();
		try {
			order.put(Fyers.SYMBOL, symbols.toFyers(o.instrument()));
		} catch (IllegalArgumentException e) {
			throw new BrokerDataException(Reason.UNAVAILABLE, e.getMessage());
		}
		order.put(Fyers.QUANTITY, o.quantity());
		order.put(Fyers.SIDE, Fyers.side(o.side()));
		order.put(Fyers.TYPE, Fyers.type(o.type()));
		order.put(Fyers.PRODUCT_TYPE, Fyers.product(o.product()));
		order.put(Fyers.LIMIT_PRICE, limited ? Fyers.price(o.price()) : BigDecimal.ZERO);
		order.put(Fyers.STOP_PRICE, Fyers.price(o.triggerPrice()));
		return order;
	}
}
