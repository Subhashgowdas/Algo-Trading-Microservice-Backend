package com.algotrade.email.smtp;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.EmailProperties.Delivery;
import com.algotrade.email.EmailRecipientRejectedException;
import com.algotrade.email.EmailSendException;
import com.algotrade.email.EmailSender;

/**
 * Sends through the first provider that works, in configured order.
 * <ul>
 *   <li>A provider whose login was rejected, or that is paused, is skipped without waiting on it.</li>
 *   <li>A temporary error is retried once on the same provider, then the next provider is tried.</li>
 *   <li>A rejected recipient or message stops at once: another provider would refuse it too.</li>
 *   <li>Sending runs on {@code senderThreads} threads with a bounded queue, so a slow provider holds
 *       at most that many connections; the caller waits at most {@code sendTimeout} in total.</li>
 *   <li>Log lines keep the caller's request id; addresses are masked.</li>
 * </ul>
 */
public final class FailoverEmailSender implements EmailSender, DisposableBean {

	private static final Logger log = LoggerFactory.getLogger(FailoverEmailSender.class);

	/** Pauses between retries; replaced in tests. */
	public interface Sleeper {
		void sleep(Duration duration) throws InterruptedException;
	}

	private final List<ProviderState> providers;
	private final Delivery delivery;
	private final Executor executor;
	private final Sleeper sleeper;
	private final Clock clock;
	private final EmailMetrics metrics;
	private final ThreadPoolTaskExecutor ownedExecutor;

	public FailoverEmailSender(List<ProviderState> providers, Delivery delivery, EmailMetrics metrics) {
		this(providers, delivery, newExecutor(delivery), duration -> Thread.sleep(duration), Clock.systemUTC(), metrics);
	}

	public FailoverEmailSender(List<ProviderState> providers, Delivery delivery, Executor executor, Sleeper sleeper,
			Clock clock, EmailMetrics metrics) {
		if (providers.isEmpty()) {
			throw new IllegalArgumentException("At least one email provider is required");
		}
		this.providers = List.copyOf(providers);
		this.delivery = delivery;
		this.executor = executor;
		this.sleeper = sleeper;
		this.clock = clock;
		this.metrics = metrics;
		this.ownedExecutor = executor instanceof ThreadPoolTaskExecutor pool ? pool : null;
	}

	@Override
	public String send(EmailMessage message) {
		if (providers.stream().noneMatch(p -> p.isAvailable(clock.instant()))) {
			metrics.failed(message.category(), "NO_PROVIDER");
			log.error("Email to {} not sent: no provider available ({})", mask(message.to()), summary());
			throw new EmailSendException("No email provider is available");
		}
		AtomicBoolean abandoned = new AtomicBoolean();
		CompletableFuture<String> sending;
		try {
			sending = CompletableFuture.supplyAsync(() -> deliver(message, abandoned), executor);
		} catch (RejectedExecutionException ex) {
			metrics.failed(message.category(), "QUEUE_FULL");
			log.error("Email queue full ({} waiting); not sending to {}", delivery.queueCapacity(), mask(message.to()));
			throw new EmailSendException("Email queue is full", ex);
		}
		try {
			return sending.get(delivery.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
		} catch (ExecutionException ex) {
			throw ex.getCause() instanceof EmailSendException failure
					? failure
					: new EmailSendException("Email send failed", ex.getCause());
		} catch (TimeoutException ex) {
			abandoned.set(true);
			metrics.failed(message.category(), "TIMEOUT");
			log.error("Email to {} not sent within {}s; giving up", mask(message.to()), delivery.sendTimeout().toSeconds());
			throw new EmailSendException("Email not sent within " + delivery.sendTimeout().toSeconds() + "s", ex);
		} catch (InterruptedException ex) {
			abandoned.set(true);
			Thread.currentThread().interrupt();
			throw new EmailSendException("Interrupted while sending email", ex);
		}
	}

	/** Runs on a sender thread: the provider name, or an exception. */
	private String deliver(EmailMessage message, AtomicBoolean abandoned) {
		List<String> failures = new ArrayList<>();
		EmailSendException last = null;
		for (ProviderState provider : providers) {
			if (!provider.isAvailable(clock.instant())) {
				failures.add(provider.name() + ": " + provider.status(clock.instant()));
				continue;
			}
			for (int attempt = 1; attempt <= 2; attempt++) {
				if (abandoned.get()) {
					throw new EmailSendException("Email abandoned: the caller stopped waiting");
				}
				try {
					provider.provider().send(message);
					provider.sent(clock.instant());
					metrics.sent(provider.name(), message.category());
					if (!failures.isEmpty() || attempt > 1) {
						log.info("Email to {} sent by {} after: {}", mask(message.to()), provider.name(),
								String.join("; ", failures));
					}
					return provider.name();
				} catch (Exception ex) {
					SmtpFailure failure = SmtpFailure.of(ex);
					last = new EmailSendException(provider.name() + ": " + failure.detail(), ex);
					if (!failure.kind().failOver()) {
						metrics.failed(message.category(), failure.kind().name());
						log.warn("Email to {} refused by {} ({} {}): {}", mask(message.to()), provider.name(),
								failure.kind(), failure.replyCode(), failure.detail());
						throw failure.kind() == SmtpFailure.Kind.RECIPIENT_REJECTED
								? new EmailRecipientRejectedException("The recipient address was refused", ex)
								: new EmailSendException("The email was refused: " + failure.detail(), ex);
					}
					if (failure.kind() == SmtpFailure.Kind.TEMPORARY && attempt == 1) {
						log.warn("Email to {} failed on {} ({}), retrying once: {}", mask(message.to()),
								provider.name(), failure.replyCode(), failure.detail());
						pause(delivery.retryDelay());
						continue;
					}
					record(provider, failure);
					failures.add(provider.name() + ": " + failure.kind());
					break;
				}
			}
		}
		metrics.failed(message.category(), "ALL_PROVIDERS");
		log.error("Email to {} not sent, every provider failed: {}", mask(message.to()), String.join("; ", failures));
		throw last != null ? last : new EmailSendException("No email provider is available");
	}

	private void record(ProviderState provider, SmtpFailure failure) {
		switch (failure.kind()) {
			case LOGIN_REJECTED -> {
				provider.loginRejected(failure.detail());
				log.error("Email provider {} rejected its login; not used until a login check passes. "
						+ "Check its username and password (Gmail: an app password). {}", provider.name(), failure.detail());
			}
			case QUOTA, SENDER_REJECTED -> {
				provider.pause(clock.instant(), failure.detail(), delivery.pauseFor());
				log.error("Email provider {} refused to send ({}), skipped for {}s: {}", provider.name(), failure.kind(),
						delivery.pauseFor().toSeconds(), failure.detail());
			}
			default -> provider.failed(clock.instant(), failure.detail(), delivery.failuresToPause(), delivery.pauseFor());
		}
	}

	private void pause(Duration duration) {
		try {
			sleeper.sleep(duration);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new EmailSendException("Interrupted while waiting to retry", ex);
		}
	}

	private String summary() {
		return providers.stream().map(p -> p.name() + "=" + p.status(clock.instant())).collect(Collectors.joining(", "));
	}

	@Override
	public void destroy() {
		if (ownedExecutor != null) {
			ownedExecutor.shutdown(); // lets emails in progress finish
		}
	}

	private static ThreadPoolTaskExecutor newExecutor(Delivery delivery) {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setThreadNamePrefix("email-");
		executor.setCorePoolSize(delivery.senderThreads());
		executor.setMaxPoolSize(delivery.senderThreads());
		executor.setQueueCapacity(delivery.queueCapacity());
		executor.setWaitForTasksToCompleteOnShutdown(true);
		executor.setAwaitTerminationSeconds((int) Math.max(1, delivery.sendTimeout().toSeconds()));
		executor.setTaskDecorator(FailoverEmailSender::withCallerMdc);
		executor.initialize();
		return executor;
	}

	/** Runs the task with the caller's logging context (request id). */
	static Runnable withCallerMdc(Runnable task) {
		Map<String, String> context = MDC.getCopyOfContextMap();
		return () -> {
			Map<String, String> previous = MDC.getCopyOfContextMap();
			if (context == null) {
				MDC.clear();
			} else {
				MDC.setContextMap(context);
			}
			try {
				task.run();
			} finally {
				if (previous == null) {
					MDC.clear();
				} else {
					MDC.setContextMap(previous);
				}
			}
		};
	}

	/** {@code owner@example.com} → {@code o***@example.com}: enough to follow a case in the logs. */
	public static String mask(String email) {
		if (email == null) {
			return "?";
		}
		int at = email.indexOf('@');
		return at <= 0 ? "***" : email.charAt(0) + "***" + email.substring(at);
	}
}
