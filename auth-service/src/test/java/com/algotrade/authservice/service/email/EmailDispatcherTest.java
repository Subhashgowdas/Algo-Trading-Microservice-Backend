package com.algotrade.authservice.service.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mail.MailAuthenticationException;

import com.algotrade.authservice.auth.config.EmailDeliveryProperties;
import com.algotrade.common.email.EmailService;
import com.algotrade.common.exception.EmailSendException;

class EmailDispatcherTest {

	private static final EmailDeliveryProperties DELIVERY =
			new EmailDeliveryProperties(1, 10, 3, Duration.ofSeconds(2), Duration.ofSeconds(10));

	private final List<Duration> pauses = new ArrayList<>();

	@AfterEach
	void clearMdc() {
		MDC.clear();
	}

	@Test
	void returnsOnceSent() {
		FlakySender sender = new FlakySender(0);

		inline(sender).send("owner@example.com", "Code", "123456");

		assertThat(sender.calls.get()).isEqualTo(1);
		assertThat(pauses).isEmpty();
	}

	@Test
	void retriesWithDoublingDelayUntilItWorks() {
		FlakySender sender = new FlakySender(2);

		inline(sender).send("owner@example.com", "Code", "123456");

		assertThat(sender.calls.get()).isEqualTo(3);
		assertThat(pauses).containsExactly(Duration.ofSeconds(2), Duration.ofSeconds(4));
	}

	@Test
	void failsTheCallerAfterMaxAttempts() {
		FlakySender sender = new FlakySender(Integer.MAX_VALUE);

		assertThatThrownBy(() -> inline(sender).send("owner@example.com", "Code", "123456"))
				.isInstanceOf(EmailSendException.class);
		assertThat(sender.calls.get()).isEqualTo(3);
	}

	@Test
	void rejectedLoginIsNotRetried() {
		AtomicInteger calls = new AtomicInteger();
		EmailService sender = (to, subject, body) -> {
			calls.incrementAndGet();
			throw new EmailSendException("SMTP send failed",
					new MailAuthenticationException("535-5.7.8 Username and Password not accepted"));
		};

		assertThatThrownBy(() -> inline(sender).send("owner@example.com", "Code", "123456"))
				.isInstanceOf(EmailSendException.class);
		assertThat(calls.get()).isEqualTo(1);
		assertThat(pauses).isEmpty();
	}

	@Test
	void fullQueueFailsTheRequest() {
		EmailDispatcher dispatcher = new EmailDispatcher(new FlakySender(0), DELIVERY,
				task -> { throw new RejectedExecutionException("full"); }, pauses::add);

		assertThatThrownBy(() -> dispatcher.send("owner@example.com", "Code", "123456"))
				.isInstanceOf(EmailSendException.class);
	}

	@Test
	void slowServerFailsTheRequestAfterSendTimeout() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger calls = new AtomicInteger();
		EmailService hanging = (to, subject, body) -> {
			calls.incrementAndGet();
			try {
				release.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			throw new EmailSendException("SMTP timed out");
		};
		EmailDispatcher dispatcher = new EmailDispatcher(hanging,
				new EmailDeliveryProperties(1, 10, 3, Duration.ofMillis(1), Duration.ofMillis(200)));
		try {
			assertThatThrownBy(() -> dispatcher.send("owner@example.com", "Code", "123456"))
					.isInstanceOf(EmailSendException.class)
					.hasMessageContaining("not sent within");
			release.countDown();
		} finally {
			dispatcher.destroy();
		}
		assertThat(calls.get()).as("abandoned: no retry after the caller gave up").isEqualTo(1);
	}

	@Test
	void senderThreadKeepsTheRequestId() {
		AtomicReference<String> requestIdSeen = new AtomicReference<>();
		EmailService sender = (to, subject, body) -> requestIdSeen.set(MDC.get("requestId"));
		EmailDispatcher dispatcher = new EmailDispatcher(sender, DELIVERY); // real sender pool
		try {
			MDC.put("requestId", "req-12345678");
			dispatcher.send("owner@example.com", "Code", "123456");

			assertThat(requestIdSeen.get()).isEqualTo("req-12345678");
		} finally {
			dispatcher.destroy();
		}
	}

	@Test
	void masksAddressesInLogs() {
		assertThat(EmailDispatcher.mask("owner@example.com")).isEqualTo("o***@example.com");
		assertThat(EmailDispatcher.mask("nonsense")).isEqualTo("***");
		assertThat(EmailDispatcher.mask(null)).isEqualTo("?");
	}

	private EmailDispatcher inline(EmailService sender) {
		return new EmailDispatcher(sender, DELIVERY, Runnable::run, pauses::add);
	}

	/** Fails the first {@code failures} calls. */
	private static final class FlakySender implements EmailService {
		private final int failures;
		private final AtomicInteger calls = new AtomicInteger();

		FlakySender(int failures) {
			this.failures = failures;
		}

		@Override
		public void sendEmail(String to, String subject, String body) {
			if (calls.incrementAndGet() <= failures) {
				throw new EmailSendException("SMTP down");
			}
		}
	}
}
