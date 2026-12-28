package com.algotrade.notification.alerts;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.notification.clients.OrderService;
import com.algotrade.notification.clients.PriceAlertPage.Told;
import com.algotrade.notification.clients.TradingMode;
import com.algotrade.notification.config.NotificationProperties;
import com.algotrade.notification.config.RepeatedJob;
import com.algotrade.notification.outbox.Outbox;

/** Writes to a trader when an instrument crosses the price of one of their alerts; each crossing is one email. */
@Component
public class PriceAlertEmails {

	private final OrderService orders;
	private final Outbox outbox;
	private final AlertFeed feed;
	private final ZoneId zone;
	private final Map<TradingMode, RepeatedJob> jobs;

	PriceAlertEmails(OrderService orders, Outbox outbox, AlertFeed feed, NotificationProperties properties) {
		this.orders = orders;
		this.outbox = outbox;
		this.feed = feed;
		this.zone = properties.zone();
		NotificationProperties.Alerts settings = properties.alerts();
		this.jobs = settings.prices() ? settings.sides().stream().collect(Collectors.toMap(mode -> mode,
				mode -> new RepeatedJob(PriceAlertEmail.TEMPLATE + ", " + mode.label().toLowerCase()))) : Map.of();
	}

	@Scheduled(fixedDelayString = "${app.alerts.check-every}")
	public void check() {
		jobs.forEach((mode, job) -> job.round(() -> feed.follow(PriceAlertEmail.TEMPLATE, mode,
				after -> orders.priceAlerts(mode, after), lines -> write(mode, lines))));
	}

	private void write(TradingMode mode, List<Told> lines) {
		lines.forEach(told -> outbox.add(PriceAlertEmail.TEMPLATE + ":" + mode + ":" + told.id(), told.userId(),
				PriceAlertEmail.TEMPLATE, PriceAlertEmail.model(mode, zone, told)));
	}
}
