package com.algotrade.email.smtp;

import com.algotrade.email.EmailMessage;

/**
 * One way out: an SMTP server today. Amazon SES, Brevo and Gmail all speak SMTP, so switching
 * between them is configuration; an HTTP-API provider would be another implementation.
 */
public interface EmailProvider {

	String name();

	/** Sends one email; any failure is thrown as it came (see {@link SmtpFailure}). */
	void send(EmailMessage message) throws Exception;

	/** Connects and logs in without sending anything. */
	void check() throws Exception;
}
