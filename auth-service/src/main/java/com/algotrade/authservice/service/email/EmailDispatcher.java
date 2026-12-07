package com.algotrade.authservice.service.email;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import com.algotrade.authservice.auth.config.EmailDeliveryProperties;
import com.algotrade.common.email.EmailService;
import com.algotrade.common.exception.EmailSendException;

/**
 * Sends emails in the background, so a request does not wait for the mail server (Gmail SMTP takes
 * one to three seconds) and a slow or failing server does not hold request threads.
 * <ul>
 *   <li>Each email is tried {@code maxAttempts} times, waiting {@code retryDelay}, then twice that, ...
 *       A final failure is logged; the user can ask for a new code.</li>
 *   <li>The queue is bounded. When it is full (mail server down for a while), {@link #dispatch}
 *       throws {@link EmailSendException}, which the API answers with 503 EMAIL_UNAVAILABLE.</li>
 *   <li>Log lines from the sender keep the request id of the request that queued the email.</li>
 *   <li>On shutdown, queued emails are still sent (up to 30 seconds).</li>
 * </ul>
 * Templates are rendered before dispatch, in the request, so template errors still fail the request.
 */
@Component
public class EmailDispatcher implements DisposableBean {

	private static final Logger log = LoggerFactory.getLogger(EmailDispatcher.class);

	/** Pauses between retries; replaced in tests. */
	interface Sleeper {
		void sleep(Duration duration) throws InterruptedException;
	}

	private final EmailService sender;
	private final Executor executor;
	private final EmailDeliveryProperties delivery;
	private final Sleeper sleeper;
	private final ThreadPoolTaskExecutor ownedExecutor;

	@Autowired
	public EmailDispatcher(EmailService sender, EmailDeliveryProperties delivery) {
		this(sender, delivery, newExecutor(delivery), duration -> Thread.sleep(duration));
	}

	EmailDispatcher(EmailService sender, EmailDeliveryProperties delivery, Executor executor, Sleeper sleeper) {
		this.sender = sender;
		this.delivery = delivery;
		this.executor = executor;
		this.sleeper = sleeper;
		this.ownedExecutor = executor instanceof ThreadPoolTaskExecutor pool ? pool : null;
	}

	/**
	 * Queues an email and returns at once.
	 *
	 * @throws EmailSendException if the queue is full
	 */
	public void dispatch(String to, String subject, String body) {
		try {
			executor.execute(() -> deliver(to, subject, body));
		} catch (RejectedExecutionException ex) {
			log.error("Email queue full ({} waiting); not sending to {}", delivery.queueCapacity(), mask(to));
			throw new EmailSendException("Email queue is full", ex);
		}
	}

	private void deliver(String to, String subject, String body) {
		Duration delay = delivery.retryDelay();
		for (int attempt = 1; ; attempt++) {
			try {
				sender.sendEmail(to, subject, body);
				if (attempt > 1) {
					log.info("Email to {} sent on attempt {}", mask(to), attempt);
				}
				return;
			} catch (RuntimeException ex) {
				if (attempt >= delivery.maxAttempts()) {
					log.error("Email to {} failed after {} attempts; giving up", mask(to), attempt, ex);
					return;
				}
				log.warn("Email to {} failed (attempt {} of {}), retrying in {}s: {}", mask(to), attempt,
						delivery.maxAttempts(), delay.toSeconds(), ex.getMessage());
			}
			try {
				sleeper.sleep(delay);
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				log.error("Email to {} not sent: interrupted while waiting to retry", mask(to));
				return;
			}
			delay = delay.multipliedBy(2);
		}
	}

	@Override
	public void destroy() {
		if (ownedExecutor != null) {
			ownedExecutor.shutdown(); // waits for queued emails, see newExecutor
		}
	}

	private static ThreadPoolTaskExecutor newExecutor(EmailDeliveryProperties delivery) {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setThreadNamePrefix("email-");
		executor.setCorePoolSize(delivery.senderThreads());
		executor.setMaxPoolSize(delivery.senderThreads());
		executor.setQueueCapacity(delivery.queueCapacity());
		executor.setWaitForTasksToCompleteOnShutdown(true);
		executor.setAwaitTerminationSeconds(30);
		executor.setTaskDecorator(EmailDispatcher::withCallerMdc);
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
	static String mask(String email) {
		if (email == null) {
			return "?";
		}
		int at = email.indexOf('@');
		return at <= 0 ? "***" : email.charAt(0) + "***" + email.substring(at);
	}
}
