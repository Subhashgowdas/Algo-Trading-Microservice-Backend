package com.algotrade.notification.alerts;

import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.notification.clients.JournalPage;
import com.algotrade.notification.clients.JournalPage.Line;
import com.algotrade.notification.clients.OrderService;
import com.algotrade.notification.clients.TradingMode;
import com.algotrade.notification.config.NotificationProperties;
import com.algotrade.notification.config.RepeatedJob;
import com.algotrade.notification.outbox.Outbox;

/**
 * Writes to a trader when their journal gets a line of a kind they are alerted to. Which kinds, and the
 * template for them, is configuration ({@code app.alerts.events}). Lines about the same plan that are read
 * together make one email. It starts from where the journal is when an alert is first configured.
 */
@Component
public class JournalAlerts {

	private record Alert(String template, TradingMode mode, Set<String> events, RepeatedJob job) {}

	private final OrderService orders;
	private final Outbox outbox;
	private final JournalCursors cursors;
	private final TransactionTemplate transaction;
	private final ZoneId zone;
	private final List<Alert> alerts;

	JournalAlerts(OrderService orders, Outbox outbox, JournalCursors cursors, TransactionTemplate transaction,
			NotificationProperties properties) {
		this.orders = orders;
		this.outbox = outbox;
		this.cursors = cursors;
		this.transaction = transaction;
		this.zone = properties.zone();
		NotificationProperties.Alerts settings = properties.alerts();
		this.alerts = settings.events().entrySet().stream().filter(e -> !e.getValue().isEmpty())
				.flatMap(e -> settings.sides().stream().map(mode -> new Alert(e.getKey(), mode, e.getValue(),
						new RepeatedJob(e.getKey() + ", " + mode.label().toLowerCase())))).toList();
	}

	@Scheduled(fixedDelayString = "${app.alerts.check-every}")
	public void check() {
		alerts.forEach(alert -> alert.job().round(() -> read(alert)));
	}

	private void read(Alert alert) {
		Long after = cursors.get(alert.template(), alert.mode());
		while (true) {
			JournalPage page = orders.journal(alert.mode(), alert.events(), after);
			if (after != null && page.next() == after) {
				return;
			}
			transaction.executeWithoutResult(status -> {
				byPlan(page.lines()).values().forEach(lines -> write(alert, lines));
				cursors.set(alert.template(), alert.mode(), page.next());
			});
			after = page.next();
		}
	}

	private void write(Alert alert, List<Line> lines) {
		Line last = lines.getLast();
		outbox.add(alert.template() + ":" + alert.mode() + ":" + last.id(), last.userId(), alert.template(),
				AlertEmail.model(alert.mode(), zone, lines));
	}

	private static Map<Long, List<Line>> byPlan(List<Line> lines) {
		return lines.stream().collect(Collectors.groupingBy(Line::planId, LinkedHashMap::new, Collectors.toList()));
	}
}
