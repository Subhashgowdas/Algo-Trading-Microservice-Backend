package com.algotrade.email.smtp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.EmailProperties.Provider;
import com.algotrade.email.smtp.SmtpFailure.Kind;
import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.GreenMailUtil;
import com.icegreen.greenmail.util.ServerSetupTest;

import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

/** Against a real SMTP server: what users actually receive. */
class SmtpEmailProviderTest {

	@RegisterExtension
	static GreenMailExtension smtp = new GreenMailExtension(ServerSetupTest.SMTP)
			.withConfiguration(GreenMailConfiguration.aConfig().withUser("owner@gmail.com", "owner@gmail.com", "app-password"));

	@Test
	void sendsHtmlAndTextWithAnExplicitSender() throws Exception {
		SmtpEmailProvider provider = provider("app-password");

		provider.send(new EmailMessage("user@example.com", "Your code", "<h1>123456</h1><p>Valid 5 minutes</p>", null, "REG_OTP"));

		MimeMessage received = smtp.getReceivedMessages()[0];
		InternetAddress from = (InternetAddress) received.getFrom()[0];
		assertThat(from.getAddress()).isEqualTo("owner@gmail.com");
		assertThat(from.getPersonal()).isEqualTo("AlgoTrade");
		assertThat(received.getSubject()).isEqualTo("Your code");
		String raw = GreenMailUtil.getWholeMessage(received);
		assertThat(raw).contains("text/plain").contains("text/html").contains("123456");
	}

	@Test
	void extraHeadersAreSentAndCannotSmuggleOthersIn() throws Exception {
		provider("app-password").send(new EmailMessage("user@example.com", "Report", "<p>x</p>", null, "DAILY_AUDIT",
				Map.of("List-Unsubscribe", "<https://app.example.com/u>")));

		assertThat(smtp.getReceivedMessages()[0].getHeader("List-Unsubscribe"))
				.containsExactly("<https://app.example.com/u>");
		assertThatThrownBy(() -> new EmailMessage("user@example.com", "x", "x", null, null,
				Map.of("X-A", "1\r\nBcc: other@example.com"))).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void aWrongPasswordIsFoundByTheLoginCheckAsALoginRejection() {
		SmtpEmailProvider provider = provider("wrong");

		assertThatThrownBy(provider::check).satisfies(ex -> assertThat(SmtpFailure.of(ex).kind()).isEqualTo(Kind.LOGIN_REJECTED));
	}

	@Test
	void failoverReachesTheSecondProviderWhenTheFirstRejectsItsLogin() {
		ProviderState broken = new ProviderState(provider("wrong"));
		ProviderState good = new ProviderState(provider("app-password"));
		FailoverEmailSender sender = new FailoverEmailSender(List.of(broken, good),
				new com.algotrade.email.EmailProperties.Delivery(1, 1, Duration.ofSeconds(10), Duration.ofMillis(10), 3,
						Duration.ofSeconds(60)), EmailMetrics.NONE);

		String used = sender.send(new EmailMessage("user@example.com", "Hi", "<p>x</p>", null, null));

		assertThat(used).isEqualTo("gmail");
		assertThat(broken.status(java.time.Instant.now())).isEqualTo(ProviderState.Status.LOGIN_REJECTED);
		sender.destroy();
	}

	private static SmtpEmailProvider provider(String password) {
		Provider config = new Provider(password.equals("wrong") ? "wrong-login" : "gmail", "127.0.0.1",
				ServerSetupTest.SMTP.getPort(), "owner@gmail.com", password, null, false, Duration.ofSeconds(2),
				Duration.ofSeconds(5));
		return new SmtpEmailProvider(config, "owner@gmail.com", "AlgoTrade", "owner@gmail.com");
	}
}
