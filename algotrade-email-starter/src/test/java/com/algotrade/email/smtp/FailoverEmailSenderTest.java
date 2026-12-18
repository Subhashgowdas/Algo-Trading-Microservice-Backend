package com.algotrade.email.smtp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mail.MailAuthenticationException;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.EmailProperties.Delivery;
import com.algotrade.email.EmailRecipientRejectedException;
import com.algotrade.email.EmailSendException;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;

class FailoverEmailSenderTest {

	private static final Delivery DELIVERY =
			new Delivery(1, 1, Duration.ofSeconds(5), Duration.ofMillis(10), 3, Duration.ofSeconds(60));
	private static final EmailMessage MESSAGE = new EmailMessage("user@example.com", "Code", "<p>1</p>", null, "REG_OTP");

	private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-13T10:00:00Z"));
	private final Clock clock = new Clock() {
		@Override public ZoneId getZone() { return ZoneOffset.UTC; }
		@Override public Clock withZone(ZoneId zone) { return this; }
		@Override public Instant instant() { return now.get(); }
	};
	private final List<Duration> sleeps = new ArrayList<>();
	private final List<String> sent = new ArrayList<>();

	@Test
	void theFirstProviderSendsWhenItWorks() {
		FakeProvider gmail = provider("gmail");
		FakeProvider brevo = provider("brevo");

		assertThat(sender(gmail, brevo).send(MESSAGE)).isEqualTo("gmail");
		assertThat(sent).containsExactly("gmail");
	}

	@Test
	void aTemporaryErrorIsRetriedOnceThenTheNextProviderSends() {
		FakeProvider gmail = provider("gmail", timeout(), timeout());
		FakeProvider brevo = provider("brevo");

		assertThat(sender(gmail, brevo).send(MESSAGE)).isEqualTo("brevo");
		assertThat(gmail.attempts).isEqualTo(2);
		assertThat(sleeps).containsExactly(Duration.ofMillis(10));
	}

	@Test
	void aRetrySucceedsWithoutFailingOver() {
		FakeProvider gmail = provider("gmail", timeout());
		FakeProvider brevo = provider("brevo");

		assertThat(sender(gmail, brevo).send(MESSAGE)).isEqualTo("gmail");
		assertThat(brevo.attempts).isZero();
	}

	@Test
	void aRejectedLoginIsNotRetriedAndTheProviderIsSkippedAfterwards() {
		FakeProvider gmail = provider("gmail", login(), login());
		FakeProvider brevo = provider("brevo");
		FailoverEmailSender sender = sender(gmail, brevo);

		assertThat(sender.send(MESSAGE)).isEqualTo("brevo");
		assertThat(sender.send(MESSAGE)).isEqualTo("brevo");
		assertThat(gmail.attempts).isEqualTo(1); // never asked again: repeated bad logins get accounts blocked
		assertThat(sleeps).isEmpty();
	}

	@Test
	void aRefusedRecipientStopsAtOnce() {
		FakeProvider gmail = provider("gmail", recipient());
		FakeProvider brevo = provider("brevo");

		assertThatThrownBy(() -> sender(gmail, brevo).send(MESSAGE)).isInstanceOf(EmailRecipientRejectedException.class);
		assertThat(brevo.attempts).isZero();
	}

	@Test
	void aProviderFailingRepeatedlyIsPausedThenTriedAgain() {
		FakeProvider gmail = provider("gmail", timeout(), timeout(), timeout(), timeout(), timeout(), timeout());
		FakeProvider brevo = provider("brevo");
		FailoverEmailSender sender = sender(gmail, brevo);

		for (int i = 0; i < 3; i++) {
			assertThat(sender.send(MESSAGE)).isEqualTo("brevo");
		}
		assertThat(gmail.attempts).isEqualTo(6);
		assertThat(sender.send(MESSAGE)).isEqualTo("brevo");
		assertThat(gmail.attempts).isEqualTo(6); // paused: not waited on

		now.set(now.get().plusSeconds(61));
		assertThat(sender.send(MESSAGE)).isEqualTo("gmail");
	}

	@Test
	void whenEveryProviderFailsTheCallerGetsAnEmailSendException() {
		FakeProvider gmail = provider("gmail", timeout(), timeout());
		FakeProvider brevo = provider("brevo", login());

		assertThatThrownBy(() -> sender(gmail, brevo).send(MESSAGE))
				.isInstanceOf(EmailSendException.class)
				.isNotInstanceOf(EmailRecipientRejectedException.class)
				.hasMessageContaining("brevo");
	}

	@Test
	void withNoProviderAvailableItFailsWithoutWaiting() {
		FakeProvider gmail = provider("gmail", login());
		FailoverEmailSender sender = sender(gmail);
		assertThatThrownBy(() -> sender.send(MESSAGE)).isInstanceOf(EmailSendException.class);

		assertThatThrownBy(() -> sender.send(MESSAGE)).hasMessageContaining("No email provider is available");
		assertThat(gmail.attempts).isEqualTo(1);
	}

	@Test
	void sendsKeepTheCallersRequestId() {
		AtomicReference<String> seen = new AtomicReference<>();
		FakeProvider gmail = new FakeProvider("gmail") {
			@Override
			public void send(EmailMessage message) {
				seen.set(MDC.get("requestId"));
			}
		};
		Executor otherThread = task -> {
			Thread thread = new Thread(FailoverEmailSender.withCallerMdc(task));
			thread.start();
		};
		FailoverEmailSender sender = new FailoverEmailSender(List.of(new ProviderState(gmail)), DELIVERY, otherThread,
				d -> {}, clock, EmailMetrics.NONE);

		MDC.put("requestId", "req-1");
		try {
			sender.send(MESSAGE);
		} finally {
			MDC.clear();
		}
		assertThat(seen.get()).isEqualTo("req-1");
	}

	@Test
	void addressesAreMaskedInLogs() {
		assertThat(FailoverEmailSender.mask("owner@example.com")).isEqualTo("o***@example.com");
		assertThat(FailoverEmailSender.mask(null)).isEqualTo("?");
	}

	// ---------------------------------------------------------------- helpers

	private FailoverEmailSender sender(FakeProvider... providers) {
		List<ProviderState> states = java.util.Arrays.stream(providers).map(ProviderState::new).toList();
		return new FailoverEmailSender(states, DELIVERY, Runnable::run, sleeps::add, clock, EmailMetrics.NONE);
	}

	private FakeProvider provider(String name, Exception... failures) {
		FakeProvider provider = new FakeProvider(name);
		provider.failures.addAll(List.of(failures));
		return provider;
	}

	private static Exception timeout() {
		return new MessagingException("x", new java.net.SocketTimeoutException("read timed out"));
	}

	private static Exception login() {
		return new MailAuthenticationException("535 Username and Password not accepted");
	}

	private static Exception recipient() {
		try {
			return new SMTPAddressFailedException(new InternetAddress("user@example.com"), "RCPT TO", 550, "550 5.1.1 no such user");
		} catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}

	private class FakeProvider implements EmailProvider {
		final String name;
		final Deque<Exception> failures = new ArrayDeque<>();
		int attempts;

		FakeProvider(String name) {
			this.name = name;
		}

		@Override
		public String name() {
			return name;
		}

		@Override
		public void send(EmailMessage message) throws Exception {
			attempts++;
			Exception failure = failures.poll();
			if (failure != null) {
				throw failure;
			}
			sent.add(name);
		}

		@Override
		public void check() {
		}
	}
}
