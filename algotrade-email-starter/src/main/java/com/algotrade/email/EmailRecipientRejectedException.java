package com.algotrade.email;

/**
 * The provider refused the recipient address (SMTP 550, 551, 553): it does not exist or cannot
 * receive mail. Not retried and not sent to another provider; services answer it with 400 so the
 * user can check the address.
 */
public class EmailRecipientRejectedException extends EmailSendException {

	private static final long serialVersionUID = 1L;

	public EmailRecipientRejectedException(String message, Throwable cause) {
		super(message, cause);
	}
}
