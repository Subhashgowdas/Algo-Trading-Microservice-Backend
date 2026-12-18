package com.algotrade.email.smtp;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;

import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;

/**
 * What a send failure means, decided once from the SMTP reply, so every service handles each case
 * the same way.
 *
 * <table>
 * <tr><th>Kind</th><th>Examples</th><th>Handling</th></tr>
 * <tr><td>LOGIN_REJECTED</td><td>535, 534, 530</td><td>next provider; this one unused until its login check passes</td></tr>
 * <tr><td>SENDER_REJECTED</td><td>sender address refused</td><td>next provider; this one paused</td></tr>
 * <tr><td>QUOTA</td><td>452, 550 5.4.5 (Gmail daily limit)</td><td>next provider; this one paused</td></tr>
 * <tr><td>TEMPORARY</td><td>421, 450, 451, 454, timeout, refused connection</td><td>retry once, then next provider</td></tr>
 * <tr><td>RECIPIENT_REJECTED</td><td>550, 551, 553 for the recipient</td><td>stop: the address is wrong</td></tr>
 * <tr><td>MESSAGE_REJECTED</td><td>552, 554, other 5xx</td><td>stop: another provider would refuse it too</td></tr>
 * </table>
 * Anything unrecognised counts as TEMPORARY: trying the next provider is the safe choice.
 */
public record SmtpFailure(Kind kind, int replyCode, String detail) {

	public enum Kind {
		LOGIN_REJECTED,
		SENDER_REJECTED,
		QUOTA,
		TEMPORARY,
		RECIPIENT_REJECTED,
		MESSAGE_REJECTED;

		/** Another provider may succeed. */
		public boolean failOver() {
			return this != RECIPIENT_REJECTED && this != MESSAGE_REJECTED;
		}
	}

	public static SmtpFailure of(Throwable error) {
		// The outermost SMTP reply wins; a bare network error only when there is no reply at all.
		SmtpFailure network = null;
		for (Throwable t : causes(error)) {
			SmtpFailure failure = classify(t);
			if (failure == null) {
				continue;
			}
			if (failure.replyCode != 0 || failure.kind != Kind.TEMPORARY) {
				return failure;
			}
			if (network == null) {
				network = failure;
			}
		}
		return network != null ? network : new SmtpFailure(Kind.TEMPORARY, 0, describe(error));
	}

	private static SmtpFailure classify(Throwable t) {
		if (t instanceof AuthenticationFailedException || t instanceof MailAuthenticationException) {
			return new SmtpFailure(Kind.LOGIN_REJECTED, 535, describe(t));
		}
		if (t instanceof SMTPAddressFailedException address) {
			int code = address.getReturnCode();
			return new SmtpFailure(code >= 500 ? Kind.RECIPIENT_REJECTED : Kind.TEMPORARY, code, describe(t));
		}
		if (t instanceof SMTPSenderFailedException sender) {
			int code = sender.getReturnCode();
			return new SmtpFailure(code >= 500 ? Kind.SENDER_REJECTED : Kind.TEMPORARY, code, describe(t));
		}
		if (t instanceof SMTPSendFailedException send) {
			return byReply(send.getReturnCode(), t);
		}
		if (t instanceof IOException) { // connect, timeout, unknown host, TLS
			return new SmtpFailure(Kind.TEMPORARY, 0, describe(t));
		}
		return null;
	}

	static SmtpFailure byReply(int code, Throwable t) {
		String text = describe(t);
		String lower = text.toLowerCase(Locale.ROOT);
		if (code == 534 || code == 535 || code == 530) {
			return new SmtpFailure(Kind.LOGIN_REJECTED, code, text);
		}
		if (code == 452 || lower.contains("5.4.5") || lower.contains("quota") || lower.contains("limit exceeded")
				|| lower.contains("rate limit")) {
			return new SmtpFailure(Kind.QUOTA, code, text);
		}
		if (code >= 400 && code < 500) {
			return new SmtpFailure(Kind.TEMPORARY, code, text);
		}
		if (code == 550 || code == 551 || code == 553) {
			return new SmtpFailure(Kind.RECIPIENT_REJECTED, code, text);
		}
		if (code >= 500) {
			return new SmtpFailure(Kind.MESSAGE_REJECTED, code, text);
		}
		return new SmtpFailure(Kind.TEMPORARY, code, text);
	}

	/** The error and everything behind it: causes, chained mail exceptions, Spring's per-message failures. */
	private static List<Throwable> causes(Throwable error) {
		Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		List<Throwable> ordered = new ArrayList<>();
		Deque<Throwable> todo = new ArrayDeque<>();
		todo.add(error);
		while (!todo.isEmpty()) {
			Throwable t = todo.poll();
			if (!seen.add(t)) {
				continue;
			}
			ordered.add(t);
			if (t.getCause() != null) {
				todo.add(t.getCause());
			}
			if (t instanceof MessagingException mail && mail.getNextException() != null) {
				todo.add(mail.getNextException());
			}
			if (t instanceof MailSendException send) {
				todo.addAll(send.getFailedMessages().values());
				todo.addAll(List.of(send.getMessageExceptions()));
			}
		}
		return ordered;
	}

	private static String describe(Throwable t) {
		String message = t.getMessage();
		return message == null ? t.getClass().getSimpleName() : message.strip();
	}
}
