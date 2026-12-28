package com.algotrade.email.smtp;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

/**
 * Logs in to every provider once the service has started, then every {@code recheckInterval}, so
 * a wrong password or an unreachable server shows in the log and on the health page before any
 * user waits for an email. Runs on its own thread: a slow provider never delays startup.
 */
public final class ProviderChecker implements ApplicationListener<ApplicationReadyEvent>, DisposableBean {

	private static final Logger log = LoggerFactory.getLogger(ProviderChecker.class);

	private final List<ProviderState> providers;
	private final Duration interval;
	private final Clock clock;
	private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
		Thread thread = new Thread(task, "email-provider-check");
		thread.setDaemon(true);
		return thread;
	});

	public ProviderChecker(List<ProviderState> providers, Duration interval, Clock clock) {
		this.providers = List.copyOf(providers);
		this.interval = interval;
		this.clock = clock;
	}

	@Override
	public void onApplicationEvent(ApplicationReadyEvent event) {
		scheduler.scheduleWithFixedDelay(this::checkAll, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
	}

	public void checkAll() {
		for (ProviderState provider : providers) {
			check(provider);
		}
	}

	void check(ProviderState provider) {
		ProviderState.Status before = provider.status(clock.instant());
		SmtpFailure failure = null;
		try {
			provider.provider().check();
		} catch (Exception ex) {
			failure = SmtpFailure.of(ex);
		}
		provider.checked(clock.instant(), failure);
		ProviderState.Status after = provider.status(clock.instant());
		if (after == before && before != ProviderState.Status.UNKNOWN) {
			return; // log changes only
		}
		if (failure == null) {
			log.info("Email provider {}: login OK", provider.name());
		} else if (failure.kind() == SmtpFailure.Kind.LOGIN_REJECTED) {
			log.error("Email provider {}: login REJECTED, not used until fixed. Check its username and password "
					+ "(Gmail: an app password of that account). {}", provider.name(), failure.detail());
		} else {
			log.warn("Email provider {}: not reachable ({}); still tried when sending. {}", provider.name(),
					failure.kind(), failure.detail());
		}
	}

	@Override
	public void destroy() {
		scheduler.shutdownNow();
	}
}
