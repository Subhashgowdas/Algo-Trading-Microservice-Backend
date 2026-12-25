package com.algotrade.notification.outbox;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.EmailRecipientRejectedException;
import com.algotrade.email.EmailSendException;
import com.algotrade.notification.NotificationTest;
import com.algotrade.notification.outbox.Email.Status;

/** What becomes of a stored email. */
class EmailWorkerTest extends NotificationTest {

	private static final Map<String, Object> MODEL = Map.of("side", "Live", "paper", false, "title", "GTT triggered", "instrument",
			"NSE:INFY", "broker", "Zerodha", "direction", "Long", "quantity", 10, "planId", 12, "events", List.of());

	@Autowired private Outbox outbox;
	@Autowired private EmailWorker worker;
	@Autowired private Suppressions suppressions;

	@Test
	void anEmailIsStoredOncePerKeyAndSentOnce() {
		assertThat(outbox.add("k1", 7, "GTT_ALERT", MODEL)).isTrue();
		assertThat(outbox.add("k1", 7, "GTT_ALERT", MODEL)).isFalse();

		worker.sendDue();
		worker.sendDue();

		assertThat(mail.received).extracting(EmailMessage::to).containsExactly("owner@example.com");
		Email sent = only();
		assertThat(sent.status()).isEqualTo(Status.SENT);
		assertThat(sent.recipient()).isEqualTo("owner@example.com");
		assertThat(sent.provider()).isEqualTo("test");
		assertThat(sent.sentAt()).isEqualTo(clock.instant());
	}

	@Test
	void aFailedOneIsTriedAgainLaterAndLaterThenGivenUp() {
		outbox.add("k1", 7, "GTT_ALERT", MODEL);
		mail.failure = new EmailSendException("no provider");

		worker.sendDue();
		assertThat(only().status()).isEqualTo(Status.QUEUED);
		assertThat(only().nextAttemptAt()).isEqualTo(clock.instant().plus(Duration.ofMinutes(1)));
		assertThat(only().note()).isEqualTo("no provider");
		worker.sendDue(); // not due yet
		assertThat(only().attempts()).isEqualTo(1);

		for (int tries = 2; tries <= 7; tries++) {
			clock.add(Duration.ofHours(12));
			worker.sendDue();
			assertThat(only().attempts()).isEqualTo(tries);
		}
		assertThat(only().status()).isEqualTo(Status.FAILED);

		mail.failure = null;
		assertThat(outbox.resend(only().id())).isTrue();
		worker.sendDue();
		assertThat(only().status()).isEqualTo(Status.SENT);
		assertThat(only().note()).isNull();
	}

	@Test
	void anEmailWaitsWhileAuthServiceCannotSayWhereToSendIt() {
		SERVICES.stubFor(get(urlPathEqualTo("/internal/v1/users/7/contact")).willReturn(aResponse().withStatus(404)));
		outbox.add("k1", 7, "GTT_ALERT", MODEL);
		worker.sendDue();
		assertThat(only().status()).isEqualTo(Status.QUEUED);

		user(7, "moved@example.com");
		clock.add(Duration.ofMinutes(1));
		worker.sendDue();
		assertThat(mail.received).extracting(EmailMessage::to).containsExactly("moved@example.com");
	}

	@Test
	void anAddressItsServerRefusesIsNotWrittenToAgain() {
		mail.failure = new EmailRecipientRejectedException("550 no such mailbox", null);
		outbox.add("k1", 7, "GTT_ALERT", MODEL);
		worker.sendDue();
		assertThat(only().status()).isEqualTo(Status.SUPPRESSED);
		assertThat(suppressions.has("Owner@Example.com")).isTrue();

		mail.failure = null;
		outbox.add("k2", 7, "GTT_ALERT", MODEL);
		worker.sendDue();
		assertThat(mail.received).isEmpty();
		assertThat(outbox.list(null, null, null, null, 10)).extracting(Email::status)
				.containsExactly(Status.SUPPRESSED, Status.SUPPRESSED);
	}

	@Test
	void nothingIsSentToAGoneUserOrFromATemplateThatIsOff() {
		user(9, null);
		outbox.add("k1", 9, "GTT_ALERT", MODEL);
		worker.sendDue();
		assertThat(only().note()).isEqualTo("There is no active user with this id");

		jdbc.sql("UPDATE email_templates SET active = FALSE WHERE code = 'GTT_ALERT'").update();
		outbox.add("k2", 7, "GTT_ALERT", MODEL);
		worker.sendDue();
		assertThat(outbox.list(null, 7L, null, null, 10).getFirst().status()).isEqualTo(Status.SUPPRESSED);
		assertThat(mail.received).isEmpty();
	}

	@Test
	void oneItsTemplateCannotBeFilledWithFailsAtOnce() {
		outbox.add("k1", 7, "GTT_ALERT", Map.of("side", "Live"));
		worker.sendDue();
		assertThat(only().status()).isEqualTo(Status.FAILED);
		assertThat(only().note()).contains("title");
	}

	@Test
	void oneLeftHalfwayByACrashIsSentAgain() {
		outbox.add("k1", 7, "GTT_ALERT", MODEL);
		assertThat(outbox.claim(10)).hasSize(1);
		worker.sendDue();
		assertThat(mail.received).isEmpty();

		clock.add(Duration.ofMinutes(11));
		worker.sendDue();
		assertThat(mail.received).hasSize(1);
	}

	@Test
	void moreThanOneBatchGoesOutInARoundAndOldOnesAreDeleted() {
		for (int i = 0; i < 45; i++) {
			outbox.add("k" + i, 7, "GTT_ALERT", MODEL);
		}
		worker.sendDue();
		assertThat(mail.received).hasSize(45);

		clock.add(Duration.ofDays(91));
		outbox.add("new", 7, "GTT_ALERT", MODEL);
		worker.deleteOld();
		assertThat(only().idempotencyKey()).isEqualTo("new");
	}

	private Email only() {
		List<Email> all = outbox.list(null, null, null, null, 100);
		assertThat(all).hasSize(1);
		return all.getFirst();
	}
}
