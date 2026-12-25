package com.algotrade.email;

/**
 * Sends email. The one bean a service uses; the starter provides it from {@code algotrade.email.*}.
 *
 * <pre>
 * RenderedEmail email = templates.render("REG_OTP", Map.of("otp", code, "expiryMinutes", 5));
 * emailSender.send(EmailMessage.of(address, email, "REG_OTP"));
 * </pre>
 */
public interface EmailSender {

	/**
	 * Sends now and returns once a provider accepted the email, so the caller can tell the user
	 * "sent" truthfully. Tries the providers in their configured order and fails over to the next.
	 *
	 * @return the name of the provider that accepted it
	 * @throws EmailRecipientRejectedException the address was refused; another try will not help
	 * @throws EmailSendException              not sent: every provider failed or none is available,
	 *                                         or not done within {@code algotrade.email.delivery.send-timeout}
	 */
	String send(EmailMessage message);
}
