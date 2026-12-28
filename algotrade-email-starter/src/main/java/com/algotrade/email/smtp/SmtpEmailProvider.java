package com.algotrade.email.smtp;

import java.util.Map;
import java.util.Properties;

import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.EmailProperties.Provider;
import com.algotrade.email.template.PlainText;

import jakarta.mail.internet.MimeMessage;

/**
 * An SMTP provider from {@code algotrade.email.providers[n]}. Every message carries an explicit
 * sender, both in the From header and the SMTP envelope: without it Jakarta Mail guesses one from
 * the operating system ("can't determine local email address") and providers refuse it.
 */
public final class SmtpEmailProvider implements EmailProvider {

	private final String name;
	private final JavaMailSenderImpl mail;
	private final String from;
	private final String fromName;
	private final String replyTo;

	public SmtpEmailProvider(Provider config, String defaultFrom, String fromName, String replyTo) {
		this.name = config.displayName();
		this.from = config.from() == null || config.from().isBlank() ? defaultFrom : config.from().trim();
		this.fromName = fromName;
		this.replyTo = replyTo;
		this.mail = new JavaMailSenderImpl();
		mail.setHost(config.host().trim());
		mail.setPort(config.port());
		mail.setDefaultEncoding("UTF-8");
		Properties props = mail.getJavaMailProperties();
		if (config.hasLogin()) {
			mail.setUsername(config.username().trim());
			mail.setPassword(config.password() == null ? "" : config.password().replace(" ", "")); // Gmail shows app passwords in groups
			props.put("mail.smtp.auth", "true");
		}
		if (config.startTls()) {
			props.put("mail.smtp.starttls.enable", "true");
			props.put("mail.smtp.starttls.required", "true"); // never send a login unencrypted
		}
		props.put("mail.smtp.from", from); // envelope sender
		props.put("mail.smtp.connectiontimeout", String.valueOf(config.connectTimeout().toMillis()));
		props.put("mail.smtp.timeout", String.valueOf(config.readTimeout().toMillis()));
		props.put("mail.smtp.writetimeout", String.valueOf(config.readTimeout().toMillis()));
	}

	@Override
	public String name() {
		return name;
	}

	public String from() {
		return from;
	}

	@Override
	public void send(EmailMessage message) throws Exception {
		MimeMessage mime = mail.createMimeMessage();
		MimeMessageHelper helper = new MimeMessageHelper(mime, MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED, "UTF-8");
		helper.setFrom(from, fromName);
		if (replyTo != null && !replyTo.isBlank() && !replyTo.equalsIgnoreCase(from)) {
			helper.setReplyTo(replyTo);
		}
		helper.setTo(message.to());
		helper.setSubject(message.subject());
		helper.setText(message.text() != null ? message.text() : PlainText.of(message.html()), message.html());
		for (Map.Entry<String, String> header : message.headers().entrySet()) {
			mime.setHeader(header.getKey(), header.getValue());
		}
		mail.send(mime);
	}

	@Override
	public void check() throws Exception {
		mail.testConnection();
	}
}
