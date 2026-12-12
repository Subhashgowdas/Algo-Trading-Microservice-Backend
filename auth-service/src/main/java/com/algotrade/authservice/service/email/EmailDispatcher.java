package com.algotrade.authservice.service.email;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import com.algotrade.authservice.auth.config.EmailDeliveryProperties;
import com.algotrade.common.email.EmailService;
import com.algotrade.common.exception.EmailSendException;

import jakarta.mail.AuthenticationFailedException;

/**
 * Sends an email and returns only once the mail server has accepted it, so the caller can tell the
 * user "code sent" truthfully, or fail the request and clean up.
 * <ul>
 *   <li>Sending runs on a small pool of {@code senderThreads}: a slow or failing mail server can
 *       hold at most that many connections, and a burst waits in a bounded queue instead of
 *       opening one connection per request. A full queue fails at once.</li>
 *   <li>Temporary failures (network, server busy) are retried {@code maxAttempts} times, waiting
 *       {@code retryDelay}, then twice that, ... A rejected login is not retried: it fails the
 *       same way every time, and repeated bad logins can get the account blocked by the provider.</li>
 *   <li>The caller waits at most {@code sendTimeout} in total. After that the email is abandoned:
 *       it is not started or retried any more.</li>
 *   <li>Log lines from the sender keep the request id of the request that sent the email.</li>
 * </ul>
 * Every failure is thrown as {@link EmailSendException}, which the API answers with 503
 * EMAIL_UNAVAILABLE. Templates are rendered by the caller, so template errors fail before sending.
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
	 * Sends an email, waiting until the mail server has accepted it.
	 *
	 * @throws EmailSendException if it was not sent: rejected by the server, failed on every
	 *                            attempt, not done within {@code sendTimeout}, or the queue is full
	 */
	public void send(String to, String subject, String body) {
		AtomicBoolean abandoned = new AtomicBoolean();
		CompletableFuture<Void> sending;
		try {
			sending = CompletableFuture.runAsync(() -> deliver(to, subject, body, abandoned), executor);
		} catch (RejectedExecutionException ex) {
			log.error("Email queue full ({} waiting); not sending to {}", delivery.queueCapacity(), mask(to));
			throw new EmailSendException("Email queue is full", ex);
		}

		try {
			sending.get(delivery.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
		} catch (ExecutionException ex) {
			throw ex.getCause() instanceof EmailSendException failure
					? failure
					: new EmailSendException("Email send failed", ex.getCause());
		} catch (TimeoutException ex) {
			abandoned.set(true);
			log.error("Email to {} not sent within {}s; giving up", mask(to), delivery.sendTimeout().toSeconds());
			throw new EmailSendException("Email not sent within " + delivery.sendTimeout().toSeconds() + "s", ex);
		} catch (InterruptedException ex) {
			abandoned.set(true);
			Thread.currentThread().interrupt();
			throw new EmailSendException("Interrupted while sending email", ex);
		}
	}

	/** Runs on a sender thread. Returns when sent; throws {@link EmailSendException} otherwise. */
	private void deliver(String to, String subject, String body, AtomicBoolean abandoned) {
		Duration delay = delivery.retryDelay();
		for (int attempt = 1; ; attempt++) {
			if (abandoned.get()) {
				throw new EmailSendException("Email abandoned: the request stopped waiting");
			}
			try {
				sender.sendEmail(to, subject, body);
				if (attempt > 1) {
					log.info("Email to {} sent on attempt {}", mask(to), attempt);
				}
				return;
			} catch (RuntimeException ex) {
				EmailSendException failure = ex instanceof EmailSendException e
						? e
						: new EmailSendException("Email send failed: " + ex.getMessage(), ex);
				if (isLoginRejected(ex)) {
					log.error("Email to {} not sent: the mail server rejected the login. "
							+ "Check MAIL_USERNAME and MAIL_PASSWORD (for Gmail, an app password of that account).",
							mask(to));
					throw failure;
				}
				if (attempt >= delivery.maxAttempts()) {
					log.error("Email to {} failed after {} attempts; giving up", mask(to), attempt, ex);
					throw failure;
				}
				log.warn("Email to {} failed (attempt {} of {}), retrying in {}ms: {}", mask(to), attempt,
						delivery.maxAttempts(), delay.toMillis(), ex.getMessage());
			}
			try {
				sleeper.sleep(delay);
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new EmailSendException("Interrupted while waiting to retry", ex);
			}
			delay = delay.multipliedBy(2);
		}
	}

	/** Wrong username or password: the same result on every retry. */
	static boolean isLoginRejected(Throwable error) {
		for (Throwable t = error; t != null; t = t.getCause()) {
			if (t instanceof MailAuthenticationException || t instanceof AuthenticationFailedException) {
				return true;
			}
		}
		return false;
	}

	@Override
	public void destroy() {
		if (ownedExecutor != null) {
			ownedExecutor.shutdown(); // lets emails in progress finish, see newExecutor
		}
	}

	private static ThreadPoolTaskExecutor newExecutor(EmailDeliveryProperties delivery) {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setThreadNamePrefix("email-");
		executor.setCorePoolSize(delivery.senderThreads());
		executor.setMaxPoolSize(delivery.senderThreads());
		executor.setQueueCapacity(delivery.queueCapacity());
		executor.setWaitForTasksToCompleteOnShutdown(true);
		executor.setAwaitTerminationSeconds((int) Math.max(1, delivery.sendTimeout().toSeconds()));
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
