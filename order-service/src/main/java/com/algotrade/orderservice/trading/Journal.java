package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Appends to the order journal (order_events) in the same transaction as the change it describes,
 * so the journal and the state never disagree. Each event carries the state its plan and order
 * moved to, so the journal alone rebuilds them ({@link JournalReplay}).
 * <p>
 * Every line is also published as a {@link TradingChange}, for those who follow the trading live.
 */
@Component
public class Journal {

	private static final Logger log = LoggerFactory.getLogger(Journal.class);

	private final OrderEventRepository events;
	private final ApplicationEventPublisher publisher;
	private final Clock clock;

	public Journal(OrderEventRepository events, ApplicationEventPublisher publisher, Clock clock) {
		this.events = events;
		this.publisher = publisher;
		this.clock = clock;
	}

	/** A plan event: the plan's state as it is now. */
	public void plan(TradePlan plan, JournalEvent type, String detail) {
		plan(plan, type, detail, null);
	}

	public void plan(TradePlan plan, JournalEvent type, String detail, BigDecimal price) {
		write(type, new OrderEvent(plan.getUserId(), plan.getId(), null, type.name(), detail, plan.getStatus(), null, price,
				clock.instant()));
	}

	/** An order event: the order's state as it is now. */
	public void order(BrokerOrder order, JournalEvent type, String detail) {
		write(type, new OrderEvent(order.getUserId(), order.getPlanId(), order.getId(), type.name(), detail, null,
				order.getStatus(), order.getStatus() == OrderStatus.FILLED ? order.getFillPrice() : null,
				clock.instant()));
	}

	/**
	 * Something that needs a person: an update that could not be applied, a position without a stop,
	 * an order whose outcome stayed unknown. Journalled and logged at error level (the log is where
	 * alerts are raised from).
	 */
	public void alert(long userId, long planId, Long orderId, JournalEvent type, String detail) {
		log.error("Trading alert {} for user {} plan {} order {}: {}", type, userId, planId, orderId, detail);
		write(type, new OrderEvent(userId, planId, orderId, type.name(), detail, clock.instant()));
	}

	private void write(JournalEvent type, OrderEvent event) {
		events.save(event);
		publisher.publishEvent(new TradingChange(event.getUserId(), event.getPlanId(), event.getOrderId(), type, event.getAt()));
	}
}
