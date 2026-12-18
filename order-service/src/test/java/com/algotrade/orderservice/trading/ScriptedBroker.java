package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.algotrade.orderservice.broker.BrokerAdapter;
import com.algotrade.orderservice.broker.BrokerCapabilities;
import com.algotrade.orderservice.broker.BrokerOrderReport;
import com.algotrade.orderservice.broker.ErrorCategory;
import com.algotrade.orderservice.broker.OrderRequest;
import com.algotrade.orderservice.broker.OrderUpdateListener;
import com.algotrade.orderservice.broker.SendResult;

/**
 * A broker that does what the test says: accept, refuse, time out (with the order placed or
 * lost), throw, report fills late or twice. Unscripted sends are accepted.
 */
public class ScriptedBroker implements BrokerAdapter {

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
	public OrderUpdateListener listener;
	public boolean lookupsFail;
	public boolean cancelsTimeOut;
	private int sequence;

	public ScriptedBroker then(Next... next) {
		script.addAll(List.of(next));
		return this;
	}

	@Override
	public String code() {
		return CODE;
	}

	@Override
	public BrokerCapabilities capabilities() {
		return new BrokerCapabilities(EnumSet.allOf(OrderType.class), false);
	}

	@Override
	public SendResult place(OrderRequest request) {
		placed.add(request);
		Next next = script.isEmpty() ? Next.ACCEPT : script.poll();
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

	@Override
	public SendResult cancel(long userId, String brokerOrderId) {
		cancels.add(brokerOrderId);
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

	/** Changes the book and reports it (once). */
	public void push(String tag, OrderStatus status, BigDecimal price) {
		BrokerOrderReport now = report(book.get(tag).brokerOrderId(), tag, status, price);
		book.put(tag, now);
		listener.onUpdate(CODE, TradingHarness.USER, now);
	}

	/** Reports the order's current state again (a duplicate or late message). */
	public void resend(String tag) {
		listener.onUpdate(CODE, TradingHarness.USER, book.get(tag));
	}

	/** Reports a state without changing the book (a stale or out-of-order message). */
	public void report(String tag, OrderStatus status, String price) {
		listener.onUpdate(CODE, TradingHarness.USER,
				report(book.get(tag).brokerOrderId(), tag, status, price == null ? null : new BigDecimal(price)));
	}

	private static BrokerOrderReport report(String id, String tag, OrderStatus status, BigDecimal price) {
		return new BrokerOrderReport(id, tag, status, price, status.name(), status == OrderStatus.CANCELLED
				? "Cancelled" : null);
	}
}
