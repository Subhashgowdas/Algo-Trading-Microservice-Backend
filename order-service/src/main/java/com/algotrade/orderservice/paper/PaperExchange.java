package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.CancelRequest;
import com.algotrade.orderservice.broker.model.ConvertRequest;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.ModifyRequest;
import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.BrokerOrders;
import com.algotrade.orderservice.broker.port.OrderUpdates;
import com.algotrade.orderservice.broker.port.PositionConversion;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.orderservice.trading.OrderType;

/**
 * The paper broker: a simulated exchange behind the same adapter contract as a live broker. It
 * keeps its own book (paper_orders), fills against each trader's own prices in {@link PaperPriceBook}
 * (live from {@link PaperPrices}, or typed; see {@link PaperOrder#fillOn}, with the trader's paper slippage),
 * and reports fills and cancels through the
 * {@link OrderUpdates} after its own transaction commits, as a live broker's order stream
 * would. It knows nothing about plans, stops or money.
 */
@Component
public class PaperExchange implements BrokerOrders, PositionConversion {

	public static final String CODE = "PAPER";

	private final PaperOrderRepository book;
	private final PaperPriceBook prices;
	private final TransactionTemplate transactions;
	private final Clock clock;
	private final ObjectProvider<OrderUpdates> listener;
	private final PaperAccounts accounts;

	public PaperExchange(PaperOrderRepository book, PaperPriceBook prices, TransactionTemplate transactions,
			Clock clock, ObjectProvider<OrderUpdates> listener, PaperAccounts accounts) {
		this.accounts = accounts;
		this.book = book;
		this.prices = prices;
		this.transactions = transactions;
		this.clock = clock;
		this.listener = listener;
	}

	/** Takes the order; one that can fill at the last price fills at once. */
	@Override
	public SendResult place(OrderRequest request) {
		return ModeContext.call(TradingMode.PAPER, () -> placeNow(request));
	}

	private SendResult placeNow(OrderRequest request) {
		record Placed(PaperOrder order, boolean news) {}
		Placed placing = transactions.execute(status -> {
			PaperOrder placed = book.save(PaperOrder.of(request, clock.instant()));
			BigDecimal last = prices.quote(request.userId(), request.instrument()).map(q -> q.lastPrice()).orElse(null);
			if (last == null) {
				if (request.type() == OrderType.MARKET) {
					placed.rejected("No price for " + request.instrument() + ".", clock.instant());
				}
				return new Placed(placed, false);
			}
			return new Placed(placed, placed.fillOn(last, accounts.slippagePercent(request.userId()), clock.instant()));
		});
		PaperOrder order = placing.order();
		if (order.getStatus() == PaperOrder.Status.REJECTED) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, order.getMessage());
		}
		if (placing.news()) {
			publish(order);
		}
		return new SendResult.Accepted(order.brokerOrderId());
	}

	/** Paper keeps one book: a position is re-booked in the new product at once. */
	@Override
	public SendResult convert(ConvertRequest request) {
		return new SendResult.Accepted(request.instrument());
	}

	/** Paper's positions are AlgoTrade's own plans: there is no other book to ask. */
	@Override
	public Optional<Integer> positionQuantity(long userId, String instrument, Product product) {
		return Optional.empty();
	}

	@Override
	public SendResult cancel(CancelRequest request) {
		return ModeContext.call(TradingMode.PAPER, () -> cancelNow(request));
	}

	private SendResult cancelNow(CancelRequest request) {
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
		return ModeContext.call(TradingMode.PAPER, () -> modifyNow(request));
	}

	private SendResult modifyNow(ModifyRequest request) {
		Long id = parse(request.brokerOrderId());
		if (id == null) {
			return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "No paper order " + request.brokerOrderId() + ".");
		}
		record Changed(PaperOrder order, boolean wasOpen, boolean news) {}
		Changed changed = transactions.execute(status -> book.lock(id)
				.filter(o -> o.getUserId() == request.userId())
				.map(o -> {
					if (o.getStatus() != PaperOrder.Status.OPEN) {
						return new Changed(o, false, false);
					}
					o.repriced(request.limitPrice(), request.triggerPrice(), clock.instant());
					BigDecimal last = prices.quote(o.getUserId(), o.getInstrument()).map(q -> q.lastPrice()).orElse(null);
					return new Changed(o, true, last != null
							&& o.fillOn(last, accounts.slippagePercent(o.getUserId()), clock.instant()));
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
		if (changed.news()) {
			publish(changed.order());
		}
		return new SendResult.Accepted(changed.order().brokerOrderId());
	}

	@Override
	public Optional<BrokerOrderReport> findByTag(long userId, String tag) {
		return ModeContext.call(TradingMode.PAPER,
				() -> book.findByTagAndUserId(tag, userId).map(PaperExchange::report));
	}

	/**
	 * A new last price for one trader: every open order of theirs on the instrument that it reaches
	 * fills (or triggers), each in its own transaction, and is reported at once (so the stop and target of a fill
	 * exist before the next order is looked at). Paper's book only: the price reaches no live order,
	 * and no other trader's.
	 */
	public void onPrice(long userId, String instrument, BigDecimal last) {
		ModeContext.run(TradingMode.PAPER, () -> fillAt(userId, instrument, last));
	}

	/** Which instruments each trader has open paper orders on. */
	public Map<Long, List<String>> waiting() {
		return ModeContext.call(TradingMode.PAPER, () -> transactions.execute(status -> book.waiting().stream()
				.collect(Collectors.groupingBy(PaperOrderRepository.Waiting::userId, LinkedHashMap::new,
						Collectors.mapping(PaperOrderRepository.Waiting::instrument, Collectors.toList())))));
	}

	private void fillAt(long userId, String instrument, BigDecimal last) {
		for (Long id : book.openOn(instrument, userId)) {
			PaperOrder reached = transactions.execute(status -> book.lock(id)
					.filter(o -> o.getStatus() == PaperOrder.Status.OPEN)
					.filter(o -> o.fillOn(last, accounts.slippagePercent(userId), clock.instant()))
					.orElse(null));
			if (reached != null) {
				publish(reached);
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
				order.getStatus().name(), order.getMessage(), null, order.getLimitPrice(), order.getTriggerPrice(),
				status == OrderStatus.OPEN && order.isTriggered());
	}

	private static Long parse(String brokerOrderId) {
		if (brokerOrderId == null || !brokerOrderId.matches("P\\d{1,18}")) {
			return null;
		}
		return Long.valueOf(brokerOrderId.substring(1));
	}
}
