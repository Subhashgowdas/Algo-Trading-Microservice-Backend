package com.algotrade.marketdata.feed;

import java.util.function.Consumer;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import com.algotrade.marketdata.feed.BrokerFeed.Upkeep;

/** Everything a feed does by the clock. What goes wrong with one broker never stops another's. */
public class FeedSchedule {

	private static final Logger log = LoggerFactory.getLogger(FeedSchedule.class);

	private final BrokerFeeds feeds;

	public FeedSchedule(BrokerFeeds feeds) {
		this.feeds = feeds;
	}

	@Scheduled(fixedDelayString = "${app.stream.connect-every:1s}")
	public void connect() {
		each("price sockets", feed -> feed.upkeep().connect());
	}

	@Scheduled(fixedDelayString = "${app.stream.push-every:100ms}")
	public void push() {
		each("streams", feed -> feed.streams().push());
	}

	@Scheduled(initialDelayString = "${app.instruments.prepare-after:5s}", fixedDelayString = "${app.instruments.prepare-every:5m}")
	public void prepare() {
		each("instrument list", feed -> feed.upkeep().prepare());
	}

	@Scheduled(cron = "0 0 * * * *")
	public void tidy() {
		each("old candles", feed -> feed.upkeep().tidy());
	}

	/** Keeps the day's volatilities shortly before the close. */
	@Scheduled(cron = "${app.options.volatility-at:0 20 15 * * MON-FRI}", zone = "${app.zone:Asia/Kolkata}")
	public void keepVolatilities() {
		each("volatilities", feed -> feed.optionScan().keepDay());
	}

	@PreDestroy
	public void stop() {
		feeds.all().stream().map(BrokerFeed::upkeep).forEach(Upkeep::stop);
	}

	private void each(String what, Consumer<BrokerFeed> work) {
		for (BrokerFeed feed : feeds.all()) {
			if (!feed.access().enabled()) {
				continue;
			}
			try {
				work.accept(feed);
			} catch (RuntimeException e) {
				log.error("{}: {} not kept up", feed.broker().name(), what, e);
			}
		}
	}
}
