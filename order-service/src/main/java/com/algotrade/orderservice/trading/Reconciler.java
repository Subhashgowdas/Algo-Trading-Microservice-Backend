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

import com.algotrade.orderservice.config.ProtectionProperties;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * Keeps our order book in step with the brokers'.
 * <ul>
 *   <li><b>On start-up</b>, before any new order is accepted, every order left PENDING_SEND or
 *       UNKNOWN (a crash mid-send) is looked up by tag: found, it takes the broker's state; not
 *       found, it was never sent.</li>
 *   <li><b>Every second</b>, UNKNOWN orders whose next lookup is due (2, 5, 15, 30 s after
 *       sending), sends abandoned for 30 s, and cancels not confirmed after 5 s.</li>
 *   <li><b>GTTs</b>: an active one is read every few seconds (it may have fired or ended); one
 *       whose send had no answer is looked for.</li>
 *   <li><b>Closing orders</b>: a stop at its limit, or an exit, that has not filled in time is cancelled
 *       and the position closed at the price of then; on start-up, an exit not sent yet goes on.</li>
 *   <li><b>Late stops</b>: a position whose stop is not at the broker in the time the trader's rules give it
 *       is closed.</li>
 *   <li><b>Conversions</b>: one sent with no answer is settled from the broker's positions (2, 5,
 *       15, 30 s after sending); on start-up, one not sent yet goes on.</li>
 * </ul>
 * Paper and live are worked through one after the other, each in its own schema: a failure on one
 * side never stops the other's work.
 */
@Component
public class Reconciler {

	private static final Logger log = LoggerFactory.getLogger(Reconciler.class);
	static final Duration CANCEL_CONFIRM = Duration.ofSeconds(5);
	private static final Limit BATCH = Limit.of(100);

	private final OrderManager manager;
	private final BrokerOrderRepository orders;
	private final OrderChangeRepository changes;
	private final GttTriggerRepository gtts;
	private final TradePlanRepository plans;
	private final ProtectionProperties protectionSettings;
	private final Clock clock;

	public Reconciler(OrderManager manager, BrokerOrderRepository orders, OrderChangeRepository changes,
			GttTriggerRepository gtts, TradePlanRepository plans, ProtectionProperties protectionSettings, Clock clock) {
		this.plans = plans;
		this.manager = manager;
		this.orders = orders;
		this.changes = changes;
		this.gtts = gtts;
		this.protectionSettings = protectionSettings;
		this.clock = clock;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void recover() {
		for (TradingMode mode : TradingMode.values()) {
			ModeContext.run(mode, () -> recover(mode));
		}
		manager.markReady();
	}

	private void recover(TradingMode mode) {
		List<Long> unsettled = orders.unsettled();
		for (Long id : unsettled) {
			manager.lookup(id, true);
		}
		List<Long> changing = changes.unsettled();
		for (Long id : changing) {
			manager.verifyChange(id);
		}
		for (Long id : gtts.live()) {
			manager.checkGtt(id);
		}
		for (Long id : plans.converting()) {
			manager.verifyConvert(id, true);
			manager.resumeConvert(id);
		}
		for (Long id : plans.closing()) {
			manager.resumeExit(id);
		}
		if (!unsettled.isEmpty()) {
			log.info("Recovered {} {} order(s) left unsettled before the restart", unsettled.size(), mode);
		}
	}

	@Scheduled(fixedDelayString = "${app.trading.reconcile-every:1000}")
	public void tick() {
		if (!manager.isReady()) {
			return;
		}
		Instant now = clock.instant();
		for (TradingMode mode : TradingMode.values()) {
			try {
				ModeContext.run(mode, () -> tick(now));
			} catch (RuntimeException e) {
				log.error("Reconciling {} failed; the next tick tries again", mode, e);
			}
		}
	}

	private void tick(Instant now) {
		for (Long id : orders.dueForLookup(now, BATCH)) {
			manager.lookup(id, false);
		}
		for (Long id : orders.cancelsUnconfirmed(now.minus(CANCEL_CONFIRM), BATCH)) {
			manager.lookup(id, false);
		}
		for (Long id : changes.dueForCheck(now, BATCH)) {
			manager.verifyChange(id);
		}
		for (Long id : gtts.dueForCheck(now, BATCH)) {
			manager.checkGtt(id);
		}
		for (Long id : plans.stopsOverdue(now, BATCH)) {
			manager.stopOverdue(id);
		}
		for (Long id : orders.closingUnfilled(now.minus(protectionSettings.fillWait()), BATCH)) {
			manager.overdue(id);
		}
		for (Long id : plans.convertsDue(now, BATCH)) {
			manager.verifyConvert(id, false);
		}
	}
}
