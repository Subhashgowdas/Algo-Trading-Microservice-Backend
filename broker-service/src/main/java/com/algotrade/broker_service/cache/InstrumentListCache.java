package com.algotrade.broker_service.cache;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.algotrade.broker_service.model.Instrument;
import com.algotrade.broker_service.session.TradingCalendar;

/**
 * A broker's instrument list (tens of thousands of rows), fetched at most once per "instrument day"
 * and shared by all users: the list is the same for everyone, only the download needs some user's
 * live session. The day starts at {@code app.trading.instruments-refresh} (08:30 IST), when brokers
 * have published the new list; the first request after that fetches it again.
 * <p>
 * In memory only (too big for Redis to be worth it). Concurrent requests for the same list wait for
 * one download instead of each starting their own. A failed download is not cached.
 */
@Component
public class InstrumentListCache {

	private static final Logger log = LoggerFactory.getLogger(InstrumentListCache.class);

	private record Entry(List<Instrument> instruments, Instant validUntil) {
	}

	private final Map<String, Entry> lists = new ConcurrentHashMap<>();
	private final TradingCalendar calendar;
	private final Clock clock;

	@Autowired
	public InstrumentListCache(TradingCalendar calendar) {
		this(calendar, Clock.systemUTC());
	}

	public InstrumentListCache(TradingCalendar calendar, Clock clock) {
		this.calendar = calendar;
		this.clock = clock;
	}

	/**
	 * @param brokerCode normalized broker code
	 * @param exchange   exchange filter, or null for all
	 * @param download   fetches the list from the broker
	 */
	public List<Instrument> get(String brokerCode, String exchange, Supplier<List<Instrument>> download) {
		String key = brokerCode + ":" + (exchange == null ? "*" : exchange.trim().toUpperCase(Locale.ROOT));
		Entry cached = lists.get(key);
		if (cached != null && clock.instant().isBefore(cached.validUntil())) {
			return cached.instruments();
		}
		return lists.compute(key, (k, current) -> {
			Instant now = clock.instant();
			if (current != null && now.isBefore(current.validUntil())) {
				return current; // another request downloaded it while this one waited
			}
			List<Instrument> instruments = List.copyOf(download.get());
			log.info("Instrument list {} fetched: {} instruments, valid until {}", k, instruments.size(),
					calendar.nextInstrumentDayStart(now));
			return new Entry(instruments, calendar.nextInstrumentDayStart(now));
		}).instruments();
	}
}
