package com.algotrade.orderservice.trading;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * The settlement engine for futures and options the exchange closed at expiry, on both sides (paper the
 * same way, on its feed broker's prices). Everything about a contract comes from the instrument snapshot
 * its plan kept when it was made, never from the broker's list of the day, which drops expired contracts.
 * Each minute, for every plan still waiting or open whose contract expires today or earlier:
 * <ul>
 *   <li>Still trading: nothing.</li>
 *   <li>An entry still waiting when the contract stops trading: cancelled.</li>
 *   <li>A position whose snapshot names its settlement spot (NSE and BSE contracts): once the expiry
 *       day is over, settled at the verified close of that spot on that day, read outside the user's
 *       lock; cash or delivery as the snapshot says. A price that is not verified is never used.</li>
 *   <li>A position without one (MCX, CDS, BCD), or whose close cannot be read or is still not out the
 *       second day after: an alert once a day, until the trader settles it by hand.</li>
 * </ul>
 * A read that failed is tried again after {@link #RETRY_AFTER}.
 */
@Component
public class ExpirySettler {

	private static final Logger log = LoggerFactory.getLogger(ExpirySettler.class);
	static final Duration RETRY_AFTER = Duration.ofMinutes(5);
	private static final Set<PlanStatus> WORKING = EnumSet.of(PlanStatus.PENDING_ENTRY, PlanStatus.OPEN);

	private final OrderManager manager;
	private final TradePlanRepository plans;
	private final BrokerRegistry brokers;
	private final ExpiryHours hours;
	private final Journal journal;
	private final Clock clock;
	private final java.time.ZoneId zone;
	/** Keyed by side and plan id ({@link ModeContext#key}): when its price was last asked for and failed. */
	private final Map<String, Instant> failed = new ConcurrentHashMap<>();
	/** The day each plan's alert was last written, so it is written once a day. */
	private final Map<String, LocalDate> alerted = new ConcurrentHashMap<>();

	public ExpirySettler(OrderManager manager, TradePlanRepository plans, BrokerRegistry brokers, ExpiryHours hours,
			Journal journal, TradingProperties trading, Clock clock) {
		this.manager = manager;
		this.plans = plans;
		this.brokers = brokers;
		this.hours = hours;
		this.journal = journal;
		this.zone = trading.zone();
		this.clock = clock;
	}

	@Scheduled(fixedDelayString = "${app.trading.expiry.check-every:60000}")
	public void tick() {
		if (!manager.isReady()) {
			return;
		}
		Instant now = clock.instant();
		for (TradingMode mode : TradingMode.values()) {
			try {
				ModeContext.run(mode, () -> tick(mode, now));
			} catch (RuntimeException e) {
				log.error("Expiry settlements on {} failed; the next tick tries again", mode, e);
			}
		}
		failed.keySet().removeIf(key -> failed.get(key).isBefore(now.minus(Duration.ofHours(12))));
		LocalDate today = LocalDate.ofInstant(now, zone);
		alerted.values().removeIf(day -> day.isBefore(today.minusDays(1)));
	}

	void tick(TradingMode mode, Instant now) {
		LocalDate today = LocalDate.ofInstant(now, zone);
		for (TradePlan plan : plans.findByExpiryLessThanEqualAndStatusInOrderById(today, WORKING)) {
			if (TradingMode.of(plan.getBrokerCode()) != mode) {
				continue;
			}
			try {
				handle(plan, now, today);
			} catch (RuntimeException e) {
				log.error("Expiry of plan {} could not be handled; the next tick tries again", ModeContext.key(plan.getId()), e);
			}
		}
	}

	private void handle(TradePlan plan, Instant now, LocalDate today) {
		Optional<InstrumentSnapshot> kept = plan.snapshot();
		if (kept.isEmpty() || !hours.stopped(plan, now)) {
			return;
		}
		if (plan.getStatus() == PlanStatus.PENDING_ENTRY) {
			manager.expireWaiting(plan.getUserId(), plan.getId());
			return;
		}
		InstrumentSnapshot snapshot = kept.get();
		if (snapshot.settlementSpot() == null) {
			alertOnce(plan, now, plan.getInstrument() + " expired on " + snapshot.expiry() + ". It does not settle on an"
					+ " NSE or BSE close AlgoTrade can read, so settle it by hand with the exchange's settlement price.");
			return;
		}
		if (!today.isAfter(snapshot.expiry())) {
			return; // the verified close of the expiry day is read once that day is over
		}
		String key = ModeContext.key(plan.getId());
		Instant last = failed.get(key);
		if (last != null && now.isBefore(last.plus(RETRY_AFTER))) {
			return;
		}
		Optional<Broker> broker = brokers.find(plan.getBrokerCode());
		if (broker.isEmpty()) {
			alertOnce(plan, now, plan.getBrokerCode() + " is switched off here, so the settlement price of "
					+ plan.getInstrument() + " cannot be read: settle it by hand.");
			return;
		}
		Optional<SettlementPrice> price;
		try {
			// read before the lock is taken: no broker call inside a transaction
			price = broker.get().prices().settlementPrice(plan.getUserId(), snapshot.settlementSpot(), snapshot.expiry());
		} catch (BrokerDataException e) {
			failed.put(key, now);
			alertOnce(plan, now, "The settlement price of " + plan.getInstrument() + " (the close of "
					+ snapshot.settlementSpot() + " on " + snapshot.expiry() + ") could not be read (" + e.getMessage()
					+ "). It is asked for again every " + RETRY_AFTER.toMinutes() + " minutes; or settle it by hand.");
			return;
		}
		failed.remove(key);
		if (price.isEmpty() || !price.get().verified()) {
			if (today.isAfter(snapshot.expiry().plusDays(1))) {
				alertOnce(plan, now, "The close of " + snapshot.settlementSpot() + " on " + snapshot.expiry() + ", which "
						+ plan.getInstrument() + " settles at, is still not out as a verified price. AlgoTrade keeps"
						+ " asking; or settle it by hand with the exchange's settlement price.");
			}
			return;
		}
		if (manager.settle(plan.getUserId(), plan.getId(), price.get(), null, false)) {
			log.info("Plan {} settled at expiry: {} closed at {} ({})", key, price.get().spot(), price.get().price(),
					price.get().source());
		}
	}

	private void alertOnce(TradePlan plan, Instant now, String detail) {
		LocalDate today = LocalDate.ofInstant(now, zone);
		String key = ModeContext.key(plan.getId());
		if (today.equals(alerted.put(key, today))) {
			return;
		}
		journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.EXPIRY_UNSETTLED, detail);
	}
}
