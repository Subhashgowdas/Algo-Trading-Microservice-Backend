package com.algotrade.authservice.service.email;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.EmailSender;
import com.algotrade.email.template.EmailTemplates;

/**
 * Notices about the account that carry no code. They are best effort: the change they report has
 * already happened, so a failed send is logged and does not fail the request.
 */
@Service
public class AccountEmails {

	private static final Logger log = LoggerFactory.getLogger(AccountEmails.class);
	static final String PASSWORD_CHANGED = "PASSWORD_CHANGED";

	private final EmailSender sender;
	private final EmailTemplates templates;

	public AccountEmails(EmailSender sender, EmailTemplates templates) {
		this.sender = sender;
		this.templates = templates;
	}

	public void passwordChanged(String email) {
		try {
			sender.send(EmailMessage.of(email, templates.render(PASSWORD_CHANGED, Map.of()), PASSWORD_CHANGED));
		} catch (RuntimeException ex) {
			log.warn("Password-changed notice not sent: {}", ex.getMessage());
		}
	}
}
