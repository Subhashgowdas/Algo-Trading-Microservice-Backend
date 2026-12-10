package com.algotrade.authservice.service.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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

import com.algotrade.authservice.auth.config.EmailDeliveryProperties;
import com.algotrade.common.email.EmailService;
import com.algotrade.common.exception.EmailSendException;

class EmailDispatcherTest {

	private static final EmailDeliveryProperties DELIVERY = new EmailDeliveryProperties(1, 10, 3, Duration.ofSeconds(2));

	private final List<Duration> pauses = new ArrayList<>();

	@AfterEach
	void clearMdc() {
		MDC.clear();
	}

	@Test
	void sendsOnTheExecutor() {
		FlakySender sender = new FlakySender(0);

		inline(sender).dispatch("owner@example.com", "Code", "123456");

		assertThat(sender.calls.get()).isEqualTo(1);
		assertThat(pauses).isEmpty();
	}

	@Test
	void retriesWithDoublingDelayUntilItWorks() {
		FlakySender sender = new FlakySender(2);

		inline(sender).dispatch("owner@example.com", "Code", "123456");

		assertThat(sender.calls.get()).isEqualTo(3);
		assertThat(pauses).containsExactly(Duration.ofSeconds(2), Duration.ofSeconds(4));
	}

	@Test
	void givesUpAfterMaxAttemptsWithoutFailingTheCaller() {
		FlakySender sender = new FlakySender(Integer.MAX_VALUE);

		assertThatCode(() -> inline(sender).dispatch("owner@example.com", "Code", "123456"))
				.doesNotThrowAnyException();
		assertThat(sender.calls.get()).isEqualTo(3);
	}

	@Test
	void fullQueueFailsTheRequest() {
		EmailDispatcher dispatcher = new EmailDispatcher(new FlakySender(0), DELIVERY,
				task -> { throw new RejectedExecutionException("full"); }, pauses::add);

		assertThatThrownBy(() -> dispatcher.dispatch("owner@example.com", "Code", "123456"))
				.isInstanceOf(EmailSendException.class);
	}

	@Test
	void backgroundSendKeepsTheRequestId() throws Exception {
		CountDownLatch sent = new CountDownLatch(1);
		AtomicReference<String> requestIdSeen = new AtomicReference<>();
		EmailService sender = (to, subject, body) -> {
			requestIdSeen.set(MDC.get("requestId"));
			sent.countDown();
		};
		EmailDispatcher dispatcher = new EmailDispatcher(sender, DELIVERY); // real background executor
		try {
			MDC.put("requestId", "req-12345678");
			dispatcher.dispatch("owner@example.com", "Code", "123456");

			assertThat(sent.await(5, TimeUnit.SECONDS)).isTrue();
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
