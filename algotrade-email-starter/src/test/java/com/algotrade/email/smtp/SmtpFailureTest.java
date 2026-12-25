package com.algotrade.email.smtp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Map;

import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;

import com.algotrade.email.smtp.SmtpFailure.Kind;

import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;

class SmtpFailureTest {

	@Test
	void wrongPasswordIsALoginRejection() {
		var gmail535 = new MailAuthenticationException(new AuthenticationFailedException(
				"535-5.7.8 Username and Password not accepted"));

		assertThat(SmtpFailure.of(gmail535).kind()).isEqualTo(Kind.LOGIN_REJECTED);
		assertThat(SmtpFailure.byReply(535, new RuntimeException("5.7.8")).kind()).isEqualTo(Kind.LOGIN_REJECTED);
	}

	@Test
	void networkProblemsAreTemporary() {
		assertThat(SmtpFailure.of(new MessagingException("x", new ConnectException("refused"))).kind())
				.isEqualTo(Kind.TEMPORARY);
		assertThat(SmtpFailure.of(new MessagingException("x",
				new SocketTimeoutException("read timed out"))).kind()).isEqualTo(Kind.TEMPORARY);
		assertThat(SmtpFailure.byReply(421, new RuntimeException("4.7.0 try later")).kind()).isEqualTo(Kind.TEMPORARY);
	}

	@Test
	void gmailDailyLimitIsAQuota() throws Exception {
		var limit = new SMTPSendFailedException("DATA", 550, "550 5.4.5 Daily user sending limit exceeded",
				null, null, null, null);

		assertThat(SmtpFailure.of(new MailSendException("failed", limit)).kind()).isEqualTo(Kind.QUOTA);
	}

	@Test
	void aRefusedRecipientStopsInsteadOfFailingOver() throws Exception {
		var unknownUser = new SMTPAddressFailedException(new InternetAddress("nobody@example.com"), "RCPT TO", 550,
				"550 5.1.1 The email account that you tried to reach does not exist");
		// What JavaMailSenderImpl throws: the per-message failure inside a MailSendException, no cause.
		var spring = new MailSendException(Map.of(new Object(), new MessagingException("Invalid Addresses", unknownUser)));

		SmtpFailure failure = SmtpFailure.of(spring);

		assertThat(failure.kind()).isEqualTo(Kind.RECIPIENT_REJECTED);
		assertThat(failure.replyCode()).isEqualTo(550);
		assertThat(failure.kind().failOver()).isFalse();
	}

	@Test
	void aRefusedSenderPausesTheProvider() throws Exception {
		var sender = new SMTPSenderFailedException(new InternetAddress("me@gmail.com"), "MAIL FROM", 553,
				"553 sender not allowed");

		assertThat(SmtpFailure.of(sender).kind()).isEqualTo(Kind.SENDER_REJECTED);
		assertThat(Kind.SENDER_REJECTED.failOver()).isTrue();
	}

	@Test
	void anUnknownErrorIsTreatedAsTemporarySoTheNextProviderIsTried() {
		SmtpFailure failure = SmtpFailure.of(new MessagingException("can't determine local email address"));

		assertThat(failure.kind()).isEqualTo(Kind.TEMPORARY);
		assertThat(failure.detail()).contains("local email address");
	}
}
