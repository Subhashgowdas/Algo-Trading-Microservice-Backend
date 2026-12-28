package com.algotrade.orderservice.alerts;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * Holds every price alert that is on against its account's last prices: one read per account, with its trader's own
 * login, as its screens read them. A price that moved past an alert between two reads, or while this was not running,
 * counts as crossed. Without prices nothing is told.
 */
@Component
public class PriceAlertWatch {

	private static final Logger log = LoggerFactory.getLogger(PriceAlertWatch.class);

	/** Those whose prices one read gives. */
	private record Account(TradingMode mode, long userId, String brokerCode) {}

	/** What an account's prices were when these instruments were asked for, since when, and when they are read again. */
	private record Seen(Set<String> asked, Map<String, BigDecimal> prices, Instant since, Instant next) {}

	private final PriceAlertRepository alerts;
	private final PriceAlertService service;
	private final BrokerRegistry brokers;
	private final PriceAlertProperties settings;
	private final Clock clock;
	private final Map<Account, Seen> seen = new ConcurrentHashMap<>();

	public PriceAlertWatch(PriceAlertRepository alerts, PriceAlertService service, BrokerRegistry brokers,
			PriceAlertProperties settings, Clock clock) {
		this.alerts = alerts;
		this.service = service;
		this.brokers = brokers;
		this.settings = settings;
		this.clock = clock;
	}

	@Scheduled(fixedDelayString = "${app.price-alerts.check-every:2000}")
	public void tick() {
		for (TradingMode mode : TradingMode.values()) {
			try {
				ModeContext.run(mode, () -> tickHere(mode));
			} catch (RuntimeException e) {
				log.error("Watching the {} price alerts failed; the next tick tries again", mode, e);
			}
		}
	}

	private void tickHere(TradingMode mode) {
		Map<Account, List<PriceAlert>> on = alerts.findByActiveTrue().stream()
				.collect(Collectors.groupingBy(alert -> new Account(mode, alert.getUserId(), alert.getBrokerCode())));
		seen.keySet().removeIf(account -> account.mode() == mode && !on.containsKey(account));
		on.forEach((account, theirs) -> {
			try {
				watch(account, theirs);
			} catch (RuntimeException e) {
				log.warn("The price alerts of user {} at {} could not be watched now: {}", account.userId(), account.brokerCode(),
						e.getMessage());
			}
		});
	}

	private void watch(Account account, List<PriceAlert> theirs) {
		Instant now = clock.instant();
		Set<String> instruments = theirs.stream().map(PriceAlert::getInstrument).collect(Collectors.toSet());
		Seen before = seen.get(account);
		if (before != null && before.asked().equals(instruments) && now.isBefore(before.next())
				&& theirs.stream().noneMatch(alert -> isNew(alert, before))) {
			return;
		}
		Map<String, BigDecimal> prices = brokers.find(account.brokerCode())
				.map(broker -> broker.prices().read(account.userId(), instruments).quotes()).orElse(Map.of()).values().stream()
				.filter(quote -> quote.lastPrice() != null).collect(Collectors.toMap(DayQuote::instrument, DayQuote::lastPrice));
		boolean still = before != null && before.prices().equals(prices);
		Instant since = still ? before.since() : now;
		seen.put(account, new Seen(instruments, prices, since,
				now.isBefore(since.plus(settings.stillAfter())) ? now : now.plus(settings.stillEvery())));
		for (PriceAlert alert : theirs) {
			BigDecimal last = prices.get(alert.getInstrument());
			if (last != null && alert.concerns(last)) {
				service.seen(alert.getId(), last);
			}
		}
	}

	/** Not seen on either side yet though its price is there: it does not wait for the next slow read. */
	private static boolean isNew(PriceAlert alert, Seen before) {
		return alert.getSeenBelow() == null && before.prices().containsKey(alert.getInstrument());
	}
}
