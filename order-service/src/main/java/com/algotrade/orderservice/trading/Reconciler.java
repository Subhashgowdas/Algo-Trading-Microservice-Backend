package com.algotrade.orderservice.trading;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps our order book in step with the brokers'.
 * <ul>
 *   <li><b>On start-up</b>, before any new order is accepted, every order left PENDING_SEND or
 *       UNKNOWN (a crash mid-send) is looked up by tag: found, it takes the broker's state; not
 *       found, it was never sent.</li>
 *   <li><b>Every second</b>, UNKNOWN orders whose next lookup is due (2, 5, 15, 30 s after
 *       sending), sends abandoned for 30 s, and cancels not confirmed after 5 s.</li>
 * </ul>
 */
@Component
public class Reconciler {

	private static final Logger log = LoggerFactory.getLogger(Reconciler.class);
	static final Duration CANCEL_CONFIRM = Duration.ofSeconds(5);
	private static final Limit BATCH = Limit.of(100);

	private final OrderManager manager;
	private final BrokerOrderRepository orders;
	private final Clock clock;

	public Reconciler(OrderManager manager, BrokerOrderRepository orders, Clock clock) {
		this.manager = manager;
		this.orders = orders;
		this.clock = clock;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void recover() {
		List<Long> unsettled = orders.unsettled();
		for (Long id : unsettled) {
			manager.lookup(id, true);
		}
		manager.markReady();
		if (!unsettled.isEmpty()) {
			log.info("Recovered {} order(s) left unsettled before the restart", unsettled.size());
		}
	}

	@Scheduled(fixedDelayString = "${app.trading.reconcile-every:1000}")
	public void tick() {
		if (!manager.isReady()) {
			return;
		}
		Instant now = clock.instant();
		for (Long id : orders.dueForLookup(now, BATCH)) {
			manager.lookup(id, false);
		}
		for (Long id : orders.cancelsUnconfirmed(now.minus(CANCEL_CONFIRM), BATCH)) {
			manager.lookup(id, false);
		}
	}
}
