package com.algotrade.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.email.template.PlainText;

/**
 * {@code algotrade.email.mode=mock}: writes each email to the log instead of sending it, so a code
 * can be read from the console. For tests and local runs; never in production.
 */
public final class MockEmailSender implements EmailSender {

	private static final Logger log = LoggerFactory.getLogger(MockEmailSender.class);

	public MockEmailSender() {
		log.warn("algotrade.email.mode=mock: emails are written to this log and NOT sent. Local development only.");
	}

	@Override
	public String send(EmailMessage message) {
		log.info("MOCK EMAIL (not sent) | to: {} | subject: {} | text: {}", message.to(), message.subject(),
				message.text() != null ? message.text().replaceAll("\\s+", " ") : PlainText.oneLine(message.html()));
		return "mock";
	}
}
