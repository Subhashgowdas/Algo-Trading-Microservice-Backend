package com.algotrade.email;

import java.util.Map;
import java.util.Objects;

/**
 * One email to one recipient.
 *
 * @param to       recipient address
 * @param subject  subject line (no line breaks)
 * @param html     HTML body
 * @param text     plain-text body; null = derived from the HTML. Mail clients and spam filters
 *                 expect both parts.
 * @param category what kind of email it is (REG_OTP, DAILY_AUDIT, ...), for logs and metrics only
 * @param headers  extra mail headers (List-Unsubscribe); names and values with no line breaks
 */
public record EmailMessage(String to, String subject, String html, String text, String category,
		Map<String, String> headers) {

	public EmailMessage {
		Objects.requireNonNull(to, "to");
		Objects.requireNonNull(subject, "subject");
		Objects.requireNonNull(html, "html");
		requireOneLine(subject, "Subject");
		category = category == null || category.isBlank() ? "GENERAL" : category;
		headers = headers == null ? Map.of() : Map.copyOf(headers);
		headers.forEach((name, value) -> requireOneLine(name + value, "A mail header"));
	}

	public EmailMessage(String to, String subject, String html, String text, String category) {
		this(to, subject, html, text, category, Map.of());
	}

	public static EmailMessage of(String to, RenderedEmail email, String category) {
		return of(to, email, category, Map.of());
	}

	public static EmailMessage of(String to, RenderedEmail email, String category, Map<String, String> headers) {
		return new EmailMessage(to, email.subject(), email.html(), email.text(), category, headers);
	}

	private static void requireOneLine(String value, String what) {
		if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
			throw new IllegalArgumentException(what + " must be one line");
		}
	}
}
