package com.algotrade.notification.reports;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.notification.clients.Audit;
import com.algotrade.notification.clients.OrderService;
import com.algotrade.notification.clients.TradingMode;
import com.algotrade.notification.config.NotificationProperties;
import com.algotrade.notification.config.NotificationProperties.Schedule;
import com.algotrade.notification.config.RepeatedJob;
import com.algotrade.notification.outbox.Outbox;

/**
 * Writes each trader their audit of the day and of the week, a separate email for live and for paper
 * trading. A period is reported once; one that could not be (order-service or this service was away) is
 * reported as soon as it can, the oldest first.
 */
@Service
public class AuditReports {

	private static final Logger log = LoggerFactory.getLogger(AuditReports.class);

	private record Kind(Period period, TradingMode mode, Schedule schedule, RepeatedJob job) {}

	private final OrderService orders;
	private final Outbox outbox;
	private final ReportRuns runs;
	private final TransactionTemplate transaction;
	private final Clock clock;
	private final int catchUp;
	private final List<Kind> kinds;

	AuditReports(OrderService orders, Outbox outbox, ReportRuns runs, TransactionTemplate transaction, Clock clock,
			NotificationProperties properties) {
		this.orders = orders;
		this.outbox = outbox;
		this.runs = runs;
		this.transaction = transaction;
		this.clock = clock;
		NotificationProperties.Reports settings = properties.reports();
		this.catchUp = settings.catchUp();
		this.kinds = Arrays.stream(Period.values()).flatMap(period -> settings.sides().stream().map(mode -> new Kind(period, mode,
				period == Period.DAILY ? settings.daily() : settings.weekly(),
				new RepeatedJob(period.label() + " reports, " + mode.label().toLowerCase())))).filter(k -> k.schedule().enabled())
				.toList();
	}

	@Scheduled(fixedDelayString = "${app.reports.check-every}")
	public void sendDue() {
		kinds.forEach(kind -> kind.job().round(() -> missing(kind).forEach(to -> report(kind.period(), kind.mode(), to))));
	}

	/**
	 * Sends an audit now, also of a day that is not over, whatever was sent before; the scheduled reports
	 * go on as if nothing was asked.
	 *
	 * @param userId only this trader; null: everyone who traded
	 * @return how many traders are written to
	 */
	int sendNow(Period period, TradingMode mode, LocalDate to, Long userId) {
		LocalDate last = to == null ? LocalDate.now(clock) : to;
		String asked = ":asked-" + clock.millis();
		return (int) orders.audits(mode, period.from(last), last).stream().filter(a -> userId == null || a.userId() == userId)
				.filter(a -> add(period, a, asked)).count();
	}

	/** The last days of the periods to report now. The first time ever that is only the latest one. */
	private Deque<LocalDate> missing(Kind kind) {
		Optional<LocalDate> done = runs.last(kind.period(), kind.mode());
		Deque<LocalDate> missing = new ArrayDeque<>();
		LocalDate to = Period.due(kind.schedule(), LocalDateTime.now(clock));
		while (missing.size() < catchUp && (done.isPresent() ? to.isAfter(done.get()) : missing.isEmpty())) {
			missing.addFirst(to);
			to = kind.period().before(to);
		}
		return missing;
	}

	private void report(Period period, TradingMode mode, LocalDate to) {
		LocalDate from = period.from(to);
		List<Audit> audits = orders.audits(mode, from, to);
		transaction.executeWithoutResult(status -> {
			audits.forEach(audit -> add(period, audit, ""));
			runs.done(period, mode, from, to, audits.size());
		});
		log.info("{} report, {}, {} to {}: {} traders", period.label(), mode, from, to, audits.size());
	}

	private boolean add(Period period, Audit audit, String suffix) {
		return outbox.add(String.join(":", period.template(), audit.mode().name(), audit.to().toString(),
				Long.toString(audit.userId())) + suffix, audit.userId(), period.template(), AuditEmail.model(period, audit));
	}
}
