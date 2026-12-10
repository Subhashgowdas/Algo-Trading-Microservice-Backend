package com.algotrade.authservice.service.email;

import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import com.algotrade.common.email.EmailService;

/**
 * Local development only ({@code EMAIL_PROVIDER=mock}): writes each email to the log as one line of
 * plain text instead of sending it, so a registration or reset code can be read from the console.
 */
@Service
@ConditionalOnProperty(name = "app.email.provider", havingValue = "mock", matchIfMissing = true)
public class MockEmailService implements EmailService {

	private static final Logger log = LoggerFactory.getLogger(MockEmailService.class);
	private static final Pattern NON_CONTENT = Pattern.compile("(?is)<(style|script|head)[^>]*>.*?</\\1>");
	private static final Pattern TAG = Pattern.compile("<[^>]+>");
	private static final Pattern WHITESPACE = Pattern.compile("\\s+");

	public MockEmailService() {
		log.warn("EMAIL_PROVIDER=mock: emails are written to this log and NOT sent. Local development only.");
	}

	@Override
	public void sendEmail(String to, String subject, String body) {
		log.info("MOCK EMAIL (not sent) | to: {} | subject: {} | text: {}", to, subject, toPlainText(body));
	}

	/** The visible text of an HTML body on one line. */
	static String toPlainText(String html) {
		if (html == null) {
			return "";
		}
		String text = NON_CONTENT.matcher(html).replaceAll(" ");
		text = TAG.matcher(text).replaceAll(" ");
		text = HtmlUtils.htmlUnescape(text);
		return WHITESPACE.matcher(text).replaceAll(" ").strip();
	}
}
