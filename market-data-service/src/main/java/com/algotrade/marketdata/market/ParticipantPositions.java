package com.algotrade.marketdata.market;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.port.ParticipantSource;

/**
 * The derivative positions of institutions, brokers and clients on the last two trading days there are, so a change
 * can be shown. The exchange publishes a day's in the evening; the last day known is shown until then.
 */
public class ParticipantPositions {

	private static final Logger log = LoggerFactory.getLogger(ParticipantPositions.class);

	private static final int DAYS = 2;
	/** Holidays and weekends: two trading days are within this many days. */
	private static final int LOOK_BACK_DAYS = 10;

	private final ParticipantSource source;
	private final MarketDataProperties.Market settings;
	private final Clock clock;
	/** By day; a day once published never changes. */
	private final Map<LocalDate, Participants> known = new TreeMap<>();
	private Instant nextLook = Instant.EPOCH;

	public ParticipantPositions(ParticipantSource source, MarketDataProperties.Market settings, Clock clock) {
		this.source = source;
		this.settings = settings;
		this.clock = clock;
	}

	/** The newest first; empty when the exchange could not be reached yet. */
	public synchronized List<Participants> latest() {
		Instant now = clock.instant();
		if (!now.isBefore(nextLook)) {
			nextLook = now.plus(settings.participantsFor());
			try {
				look(LocalDate.ofInstant(now, clock.getZone()));
			} catch (RuntimeException e) {
				log.warn("Positions by participant not read: {}", e.getMessage());
			}
		}
		return List.copyOf(known.values()).reversed();
	}

	private void look(LocalDate today) {
		List<Participants> found = new ArrayList<>();
		for (LocalDate day = today; found.size() < DAYS && day.isAfter(today.minusDays(LOOK_BACK_DAYS)); day = day.minusDays(1)) {
			Participants have = known.get(day);
			(have != null ? Optional.of(have) : source.of(day)).ifPresent(found::add);
		}
		known.clear();
		found.forEach(p -> known.put(p.date(), p));
	}
}
