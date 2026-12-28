package com.algotrade.email.template.store;

import java.time.Instant;

import com.algotrade.email.template.EmailCategory;
import com.algotrade.email.template.EmailTemplate;

/**
 * A row of {@code email_templates}.
 *
 * @param text      plain-text body; null = derived from the HTML when sending
 * @param active    an inactive template is not sent
 * @param version   counts the changes; an edit names the version it was made on
 * @param updatedBy the user id of who changed it last; null: as delivered
 */
public record StoredEmailTemplate(String code, EmailCategory category, String description, String subject, String html,
		String text, boolean active, int version, String updatedBy, Instant updatedAt) {

	public EmailTemplate template() {
		return new EmailTemplate(subject, html, text);
	}
}
