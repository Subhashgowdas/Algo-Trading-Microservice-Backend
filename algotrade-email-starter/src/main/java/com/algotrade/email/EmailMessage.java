package com.algotrade.email;

import java.util.Objects;

/**
 * One email to one recipient.
 *
 * @param to       recipient address
 * @param subject  subject line (no line breaks)
 * @param html     HTML body
 * @param text     plain-text body; null = derived from the HTML. Mail clients and spam filters
 *                 expect both parts.
 * @param category what kind of email it is (REG_OTP, DAILY_REPORT, ...), for logs and metrics only
 */
public record EmailMessage(String to, String subject, String html, String text, String category) {

	public EmailMessage {
		Objects.requireNonNull(to, "to");
		Objects.requireNonNull(subject, "subject");
		Objects.requireNonNull(html, "html");
		if (subject.indexOf('\r') >= 0 || subject.indexOf('\n') >= 0) {
			throw new IllegalArgumentException("Subject must be one line");
		}
		category = category == null || category.isBlank() ? "GENERAL" : category;
	}

	public static EmailMessage of(String to, RenderedEmail email, String category) {
		return new EmailMessage(to, email.subject(), email.html(), email.text(), category);
	}
}
