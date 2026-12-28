package com.algotrade.news.sources;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.news.config.NewsProperties;
import com.algotrade.news.events.MarketEvents;
import com.algotrade.news.sources.NewsSource.Pace;
import com.algotrade.news.sources.SourceReads.LastRead;
import com.algotrade.news.stories.Stories;

/**
 * Reads every source when it is due and keeps what is new. One that fails is tried again at its next turn and
 * never holds up the others; what was kept before stays.
 */
@Component
public class NewsCollector {

	private static final Logger log = LoggerFactory.getLogger(NewsCollector.class);

	private final NewsSources sources;
	private final SourceReads reads;
	private final Stories stories;
	private final MarketEvents events;
	private final NewsProperties properties;
	private final Clock clock;

	NewsCollector(NewsSources sources, SourceReads reads, Stories stories, MarketEvents events, NewsProperties properties,
			Clock clock) {
		this.sources = sources;
		this.reads = reads;
		this.stories = stories;
		this.events = events;
		this.properties = properties;
		this.clock = clock;
	}

	@Scheduled(fixedDelayString = "${app.check-every}")
	public void collect() {
		try {
			Map<String, LastRead> last = reads.all();
			for (NewsSource source : sources.all()) {
				if (due(source.pace(), last.get(source.code()))) {
					read(source, last.get(source.code()));
				}
			}
		} catch (DataAccessException e) {
			log.warn("News not collected, the database did not answer: {}", e.getMessage());
		}
	}

	@Scheduled(cron = "0 30 3 * * *", zone = "${app.zone}")
	public void deleteOld() {
		Instant before = clock.instant().minus(properties.keepFor());
		int old = stories.deleteBefore(before) + events.deleteBefore(LocalDate.ofInstant(before, clock.getZone()));
		log.info("Deleted {} stories and events older than {} days", old, properties.keepFor().toDays());
	}

	/** What is too old to be kept is not taken in: a slow feed still lists entries of months ago. */
	private int keep(Reading reading, Instant now) {
		Instant oldest = now.minus(properties.keepFor());
		LocalDate firstDay = LocalDate.ofInstant(oldest, clock.getZone());
		return stories.add(reading.stories().stream().filter(s -> s.publishedAt().isAfter(oldest)).toList())
				+ events.add(reading.events().stream().filter(e -> !e.date().isBefore(firstDay)).toList());
	}

	private boolean due(Pace pace, LastRead last) {
		LocalDateTime now = LocalDateTime.now(clock);
		if (!pace.opens(now.toLocalTime())) {
			return false;
		}
		return last == null || !clock.instant().isBefore(last.readAt().plus(pace.every()))
				&& (pace.perDay() == 0 || last.readsOn(now.toLocalDate()) < pace.perDay());
	}

	private void read(NewsSource source, LastRead last) {
		Instant now = clock.instant();
		reads.started(source.code(), now, LocalDate.now(clock));
		try {
			Reading reading = source.read(now);
			int added = keep(reading, now);
			reads.worked(source.code(), now);
			log.debug("{}: {} new", source.code(), added);
		} catch (SourceException e) {
			// Said once, not at every turn
			if (last == null || last.error() == null) {
				log.warn("{} could not be read: {}", source.code(), e.getMessage());
			}
			reads.failed(source.code(), e.getMessage());
		} catch (DataAccessException e) {
			throw e; // the database, not this source
		} catch (RuntimeException e) {
			// One source nobody foresaw must not keep the others from being read.
			log.error("{} could not be read", source.code(), e);
			reads.failed(source.code(), "Unexpected answer");
		}
	}
}
