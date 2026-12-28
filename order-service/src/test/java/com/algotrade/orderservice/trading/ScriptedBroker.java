package com.algotrade.orderservice.trading;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.FreezeHandling;
import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.CancelRequest;
import com.algotrade.orderservice.broker.model.ConvertRequest;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.ModifyRequest;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.broker.port.BrokerAccount;
import com.algotrade.orderservice.broker.port.BrokerOrders;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.broker.port.BrokerRules;
import com.algotrade.orderservice.broker.port.OrderUpdates;
import com.algotrade.orderservice.broker.port.PositionConversion;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.support.TestBrokers;

/**
 * A broker that does what the test says: accept, refuse, time out (with the order placed or
 * lost), throw, report fills late or twice. Unscripted sends are accepted.
 */
public class ScriptedBroker implements BrokerOrders, BrokerRules, PositionConversion {

	public static final String CODE = "FAKE";

	/** What the next send does. */
	public enum Next {
		ACCEPT,
		REJECT,
		/** Times out, but the broker did take the order. */
		TIMEOUT_PLACED,
		/** Times out and the order never arrived. */
		TIMEOUT_LOST,
		/** The adapter throws (a bug, a broken connection). */
		THROW
	}

	private final Deque<Next> script = new ArrayDeque<>();
	/** The broker's book: tag → its order. */
	public final Map<String, BrokerOrderReport> book = new LinkedHashMap<>();
	public final List<OrderRequest> placed = new ArrayList<>();
	public final List<String> cancels = new ArrayList<>();
	public final List<CancelRequest> cancelRequests = new ArrayList<>();
	public final List<ModifyRequest> modifies = new ArrayList<>();
	/** The broker takes changes but its book keeps the old prices (a change that never applies). */
	public boolean changesNotApplied;
	/** The price and trigger of each order in the book: tag → {limit, trigger}. */
	private final Map<String, BigDecimal[]> prices = new LinkedHashMap<>();
	public OrderUpdates listener;
	public boolean lookupsFail;
	public boolean cancelsTimeOut;
	private int sequence;
	/** How this broker takes a stop. */
	public OrderType stopType = OrderType.SL_M;
	/** Its last price of every instrument (null: it gives none). */
	public BigDecimal last;
	/** Takes no MARKET order, as Zerodha for stock options. */
	public boolean noMarketOrders;

	public ScriptedBroker then(Next... next) {
		script.addAll(List.of(next));
		return this;
	}

	public String code() {
		return CODE;
	}

	/** A live broker offering everything, with Zerodha's limits and the exchanges' square-off times. */
	public BrokerProfile profile() {
		return new BrokerProfile(code(), false, code(), EnumSet.allOf(OrderType.class), EnumSet.allOf(Variety.class),
				EnumSet.allOf(Product.class), EnumSet.allOf(Validity.class), 25, 10, FreezeHandling.REFUSE,
				TestBrokers.SQUARE_OFF);
	}

	/** This script as a broker: orders, rules and conversion; no account or prices (never asked here). */
	public Broker broker() {
		return builder().build();
	}

	protected Broker.Builder builder() {
		return Broker.builder(profile()).orders(this).rules(this).conversion(this)
				.account(mock(BrokerAccount.class)).prices(prices());
	}

	private BrokerPrices prices() {
		BrokerPrices feed = mock(BrokerPrices.class);
		when(feed.quote(anyLong(), anyString())).thenAnswer(call -> Optional.ofNullable(last)
				.map(price -> new Quote(call.getArgument(1), price, Instant.now())));
		return feed;
	}

	@Override
	public OrderType stopType(String instrument) {
		return stopType;
	}

	@Override
	public Optional<String> refusal(String instrument, OrderType type, OrderOptions options) {
		return Optional.empty();
	}

	@Override
	public Product defaultProduct(String instrument) {
		return Product.CNC;
	}

	@Override
	public SendResult place(OrderRequest request) {
		placed.add(request);
		prices.put(request.tag(), new BigDecimal[] { request.limitPrice(), request.triggerPrice() });
		Next next = noMarketOrders && request.type() == OrderType.MARKET ? Next.REJECT
				: script.isEmpty() ? Next.ACCEPT : script.poll();
		String id = "B" + (++sequence);
		return switch (next) {
			case ACCEPT -> {
				book.put(request.tag(), report(id, request.tag(), OrderStatus.OPEN, null));
				yield new SendResult.Accepted(id);
			}
			case REJECT -> new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Insufficient margin");
			case TIMEOUT_PLACED -> {
				book.put(request.tag(), report(id, request.tag(), OrderStatus.OPEN, null));
				yield new SendResult.Unknown("read timed out");
			}
			case TIMEOUT_LOST -> new SendResult.Unknown("connect timed out");
			case THROW -> throw new IllegalStateException("socket closed");
		};
	}

	private final Deque<Next> convertScript = new ArrayDeque<>();
	public final List<ConvertRequest> converts = new ArrayList<>();
	/** The broker's net position per instrument and product ("NSE:INFY|CNC"), moved by conversions. */
	public final Map<String, Integer> positions = new LinkedHashMap<>();
	public boolean positionsFail;

	public ScriptedBroker thenConvert(Next... next) {
		convertScript.addAll(List.of(next));
		return this;
	}

	@Override
	public SendResult convert(ConvertRequest request) {
		converts.add(request);
		Next next = convertScript.isEmpty() ? Next.ACCEPT : convertScript.poll();
		if (next == Next.ACCEPT || next == Next.TIMEOUT_PLACED) {
			int signed = request.side() == com.algotrade.orderservice.trading.OrderSide.BUY ? request.quantity()
					: -request.quantity();
			positions.merge(request.instrument() + "|" + request.from(), -signed, Integer::sum);
			positions.merge(request.instrument() + "|" + request.to(), signed, Integer::sum);
		}
		return switch (next) {
			case ACCEPT -> new SendResult.Accepted(request.instrument());
			case REJECT -> new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Insufficient funds to convert");
			case TIMEOUT_PLACED, TIMEOUT_LOST -> new SendResult.Unknown("read timed out");
			case THROW -> throw new IllegalStateException("socket closed");
		};
	}

	@Override
	public Optional<Integer> positionQuantity(long userId, String instrument, Product product) {
		if (positionsFail) {
			throw new IllegalStateException("broker unreachable");
		}
		return Optional.of(positions.getOrDefault(instrument + "|" + product, 0));
	}

	@Override
	public SendResult cancel(CancelRequest request) {
		String brokerOrderId = request.brokerOrderId();
		cancels.add(brokerOrderId);
		cancelRequests.add(request);
		if (cancelsTimeOut) {
			return new SendResult.Unknown("read timed out");
		}
		Map.Entry<String, BrokerOrderReport> entry = book.entrySet().stream()
				.filter(e -> e.getValue().brokerOrderId().equals(brokerOrderId)).findFirst().orElse(null);
		if (entry == null || entry.getValue().status() != OrderStatus.OPEN) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Order is not open");
		}
		push(entry.getKey(), OrderStatus.CANCELLED, null);
		return new SendResult.Accepted(brokerOrderId);
	}

	@Override
	public SendResult modify(ModifyRequest request) {
		modifies.add(request);
		Next next = script.isEmpty() ? Next.ACCEPT : script.poll();
		Map.Entry<String, BrokerOrderReport> entry = book.entrySet().stream()
				.filter(e -> e.getValue().brokerOrderId().equals(request.brokerOrderId())).findFirst().orElse(null);
		boolean open = entry != null && entry.getValue().status() == OrderStatus.OPEN;
		if (open && !changesNotApplied && (next == Next.ACCEPT || next == Next.TIMEOUT_PLACED)) {
			prices.put(entry.getKey(), new BigDecimal[] { request.limitPrice(), request.triggerPrice() });
			book.put(entry.getKey(), report(entry.getValue().brokerOrderId(), entry.getKey(), OrderStatus.OPEN, null));
		}
		return switch (next) {
			case ACCEPT -> open ? new SendResult.Accepted(request.brokerOrderId())
					: new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Order is not open");
			case REJECT -> new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Trigger price is too far");
			case TIMEOUT_PLACED, TIMEOUT_LOST -> new SendResult.Unknown("read timed out");
			case THROW -> throw new IllegalStateException("socket closed");
		};
	}

	@Override
	public Optional<BrokerOrderReport> findByTag(long userId, String tag) {
		if (lookupsFail) {
			throw new IllegalStateException("broker unreachable");
		}
		return Optional.ofNullable(book.get(tag));
	}

	// ---------------------------------------------------------------- the broker acting

	/** The broker fills the order with this tag and reports it. */
	public void fill(String tag, String price) {
		push(tag, OrderStatus.FILLED, new BigDecimal(price));
	}

	/** The price reached the trigger of the stop order with this tag; its limit is not met yet. */
	public void trigger(String tag) {
		BrokerOrderReport now = book.get(tag);
		listener.onUpdate(CODE, TradingHarness.USER, new BrokerOrderReport(now.brokerOrderId(), tag, OrderStatus.OPEN, null,
				"OPEN", null, null, prices.get(tag)[0], prices.get(tag)[1], true));
	}

	/** The broker cancelled the order with this tag after {@code filled} units of it had filled. */
	public void cancelledAfter(String tag, int filled) {
		BrokerOrderReport now = new BrokerOrderReport(book.get(tag).brokerOrderId(), tag, OrderStatus.CANCELLED, null,
				"CANCELLED", "Cancelled", filled);
		book.put(tag, now);
		listener.onUpdate(CODE, TradingHarness.USER, now);
	}

	/** Changes the book and reports it (once). */
	public void push(String tag, OrderStatus status, BigDecimal price) {
		BrokerOrderReport now = report(book.get(tag).brokerOrderId(), tag, status, price);
		book.put(tag, now);
		listener.onUpdate(CODE, TradingHarness.USER, now);
	}

	/** The broker's book shows new prices for the order with this tag, without saying so yet. */
	public void reprice(String tag, String limit, String trigger) {
		prices.put(tag, new BigDecimal[] { limit == null ? null : new BigDecimal(limit), trigger == null ? null : new BigDecimal(trigger) });
	}

	/** Reports the order's current state again (a duplicate or late message). */
	public void resend(String tag) {
		BrokerOrderReport now = book.get(tag);
		listener.onUpdate(CODE, TradingHarness.USER, report(now.brokerOrderId(), tag, now.status(), now.fillPrice()));
	}

	/** Reports a state without changing the book (a stale or out-of-order message). */
	public void report(String tag, OrderStatus status, String price) {
		listener.onUpdate(CODE, TradingHarness.USER,
				report(book.get(tag).brokerOrderId(), tag, status, price == null ? null : new BigDecimal(price)));
	}

	private BrokerOrderReport report(String id, String tag, OrderStatus status, BigDecimal price) {
		BigDecimal[] now = prices.getOrDefault(tag, new BigDecimal[2]);
		return new BrokerOrderReport(id, tag, status, price, status.name(), status == OrderStatus.CANCELLED
				? "Cancelled" : null, null, now[0], now[1]);
	}
}
