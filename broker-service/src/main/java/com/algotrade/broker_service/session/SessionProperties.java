package com.algotrade.broker_service.session;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Broker session timing ({@code app.session} in application.yaml).
 *
 * @param warnings  how long before a session ends the user is warned, e.g. [10m, 5m]; the largest
 *                  one is also when a session starts to count as "expiring soon"
 * @param sweepCron when ended session tokens are removed from the database (zone: the trading zone)
 * @param duePoll   how often due warnings are looked for
 */
@ConfigurationProperties("app.session")
public record SessionProperties(List<Duration> warnings, String sweepCron, Duration duePoll) {

	public SessionProperties {
		warnings = warnings == null || warnings.isEmpty()
				? List.of(Duration.ofMinutes(10), Duration.ofMinutes(5))
				: warnings.stream().filter(d -> d.isPositive()).sorted(Comparator.reverseOrder()).distinct().toList();
		sweepCron = sweepCron == null || sweepCron.isBlank() ? "0 15 6 * * *" : sweepCron;
		duePoll = duePoll == null || !duePoll.isPositive() ? Duration.ofSeconds(15) : duePoll;
	}

	/** A session ending within this time is "expiring soon". */
	public Duration expiringSoon() {
		return warnings.isEmpty() ? Duration.ZERO : warnings.getFirst();
	}
}
