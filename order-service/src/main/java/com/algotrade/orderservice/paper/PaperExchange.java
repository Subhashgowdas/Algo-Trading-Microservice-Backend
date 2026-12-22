package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.EnumSet;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.BrokerAdapter;
import com.algotrade.orderservice.broker.BrokerCapabilities;
import com.algotrade.orderservice.broker.BrokerOrderReport;
import com.algotrade.orderservice.broker.CancelRequest;
import com.algotrade.orderservice.broker.ConvertRequest;
import com.algotrade.orderservice.broker.ModifyRequest;
import com.algotrade.orderservice.broker.ErrorCategory;
import com.algotrade.orderservice.broker.OrderRequest;
import com.algotrade.orderservice.broker.OrderUpdateListener;
import com.algotrade.orderservice.broker.Product;
import com.algotrade.orderservice.broker.SendResult;
import com.algotrade.orderservice.broker.Validity;
import com.algotrade.orderservice.broker.Variety;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.orderservice.trading.OrderType;

/**
 * The paper broker: a simulated exchange behind the same adapter contract as a live broker. It
 * keeps its own book (paper_orders), fills against {@link PaperPriceBook} (see
 * {@link PaperOrder#fillPriceAt}), and reports fills and cancels through the
 * {@link OrderUpdateListener} after its own transaction commits, as a live broker's order stream
 * would. It knows nothing about plans, stops or money.
 */
@Component
public class PaperExchange implements BrokerAdapter {

	public static final String CODE = "PAPER";

	private static final BrokerCapabilities CAPABILITIES = new BrokerCapabilities(
			EnumSet.of(OrderType.MARKET, OrderType.LIMIT, OrderType.SL_M), EnumSet.of(Variety.REGULAR),
			EnumSet.allOf(Product.class), EnumSet.of(Validity.DAY), true); // a product changes nothing on paper

	private final PaperOrderRepository book;
	private final PaperPriceBook prices;
	private final TransactionTemplate transactions;
	private final Clock clock;
	private final ObjectProvider<OrderUpdateListener> listener;

	public PaperExchange(PaperOrderRepository book, PaperPriceBook prices, TransactionTemplate transactions,
			Clock clock, ObjectProvider<OrderUpdateListener> listener) {
		this.book = book;
		this.prices = prices;
		this.transactions = transactions;
		this.clock = clock;
		this.listener = listener;
	}

	@Override
	public String code() {
		return CODE;
	}

	@Override
	public BrokerCapabilities capabilities() {
		return CAPABILITIES;
	}

	/** Takes the order; one that can fill at the last price fills at once. */
	@Override
	public SendResult place(OrderRequest request) {
		PaperOrder order = transactions.execute(status -> {
			PaperOrder placed = book.save(PaperOrder.of(request, clock.instant()));
			BigDecimal last = prices.quote(request.instrument()).map(q -> q.lastPrice()).orElse(null);
			if (last == null) {
				if (request.type() == OrderType.MARKET) {
					placed.rejected("No price for " + request.instrument() + ".", clock.instant());
				}
				return placed;
			}
			BigDecimal fillAt = placed.fillPriceAt(last);
			if (fillAt != null) {
				placed.filled(fillAt, clock.instant());
			}
			return placed;
		});
		if (order.getStatus() == PaperOrder.Status.REJECTED) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, order.getMessage());
		}
		if (order.getStatus() == PaperOrder.Status.FILLED) {
			publish(order);
		}
		return new SendResult.Accepted(order.brokerOrderId());
	}

	/** Paper keeps one book: a position is re-booked in the new product at once. */
	@Override
	public SendResult convert(ConvertRequest request) {
		return new SendResult.Accepted(request.instrument());
	}

	@Override
	public SendResult cancel(CancelRequest request) {
		long userId = request.userId();
		String brokerOrderId = request.brokerOrderId();
		Long id = parse(brokerOrderId);
		if (id == null) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "No paper order " + brokerOrderId + ".");
		}
		PaperOrder order = transactions.execute(status -> book.lock(id)
				.filter(o -> o.getUserId() == userId)
				.map(o -> {
					if (o.getStatus() == PaperOrder.Status.OPEN) {
						o.cancelled(clock.instant());
					}
					return o;
				})
				.orElse(null));
		if (order == null) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "No paper order " + brokerOrderId + ".");
		}
		if (order.getStatus() != PaperOrder.Status.CANCELLED) {
			// As at a real broker: an order that already filled cannot be cancelled.
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER,
					"Order " + brokerOrderId + " is " + order.getStatus() + ".");
		}
		publish(order);
		return new SendResult.Accepted(order.brokerOrderId());
	}

	/** Changes an open order's prices; one the last price now reaches fills at once. */
	@Override
	public SendResult modify(ModifyRequest request) {
		Long id = parse(request.brokerOrderId());
		if (id == null) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "No paper order " + request.brokerOrderId() + ".");
		}
		record Changed(PaperOrder order, boolean wasOpen) {}
		Changed changed = transactions.execute(status -> book.lock(id)
				.filter(o -> o.getUserId() == request.userId())
				.map(o -> {
					if (o.getStatus() != PaperOrder.Status.OPEN) {
						return new Changed(o, false);
					}
					o.repriced(request.limitPrice(), request.triggerPrice(), clock.instant());
					BigDecimal last = prices.quote(o.getInstrument()).map(q -> q.lastPrice()).orElse(null);
					BigDecimal fillAt = last == null ? null : o.fillPriceAt(last);
					if (fillAt != null) {
						o.filled(fillAt, clock.instant());
					}
					return new Changed(o, true);
				})
				.orElse(null));
		if (changed == null) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "No paper order " + request.brokerOrderId() + ".");
		}
		if (!changed.wasOpen()) {
			// As at a real broker: a filled or cancelled order cannot be changed.
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER,
					"Order " + request.brokerOrderId() + " is " + changed.order().getStatus() + ".");
		}
		if (changed.order().getStatus() == PaperOrder.Status.FILLED) {
			publish(changed.order());
		}
		return new SendResult.Accepted(changed.order().brokerOrderId());
	}

	@Override
	public Optional<BrokerOrderReport> findByTag(long userId, String tag) {
		return book.findByTagAndUserId(tag, userId).map(PaperExchange::report);
	}

	/**
	 * A new last price: every open order on the instrument that it reaches fills, each in its own
	 * transaction, and is reported at once (so the stop and target of a fill exist before the next
	 * order is looked at).
	 */
	public void onPrice(String instrument, BigDecimal last) {
		for (Long id : book.openOn(instrument)) {
			PaperOrder filled = transactions.execute(status -> book.lock(id)
					.filter(o -> o.getStatus() == PaperOrder.Status.OPEN)
					.map(o -> {
						BigDecimal fillAt = o.fillPriceAt(last);
						if (fillAt == null) {
							return null;
						}
						o.filled(fillAt, clock.instant());
						return o;
					})
					.orElse(null));
			if (filled != null) {
				publish(filled);
			}
		}
	}

	private void publish(PaperOrder order) {
		listener.getObject().onUpdate(CODE, order.getUserId(), report(order));
	}

	private static BrokerOrderReport report(PaperOrder order) {
		OrderStatus status = switch (order.getStatus()) {
			case OPEN -> OrderStatus.OPEN;
			case FILLED -> OrderStatus.FILLED;
			case CANCELLED -> OrderStatus.CANCELLED;
			case REJECTED -> OrderStatus.REJECTED;
		};
		return new BrokerOrderReport(order.brokerOrderId(), order.getTag(), status, order.getFillPrice(),
				order.getStatus().name(), order.getMessage(), null, order.getLimitPrice(), order.getTriggerPrice());
	}

	private static Long parse(String brokerOrderId) {
		if (brokerOrderId == null || !brokerOrderId.matches("P\\d{1,18}")) {
			return null;
		}
		return Long.valueOf(brokerOrderId.substring(1));
	}
}
