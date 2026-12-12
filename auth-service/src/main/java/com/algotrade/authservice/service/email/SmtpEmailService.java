package com.algotrade.authservice.service.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.algotrade.common.email.EmailService;
import com.algotrade.common.exception.EmailSendException;

import jakarta.mail.internet.MimeMessage;

@Service
@ConditionalOnProperty(name = "app.email.provider", havingValue = "smtp")
public class SmtpEmailService implements EmailService {

	private static final Logger log = LoggerFactory.getLogger(SmtpEmailService.class);
	private final JavaMailSender mailSender;

	public SmtpEmailService(JavaMailSender mailSender,
			@Value("${spring.mail.username:}") String username,
			@Value("${spring.mail.password:}") String password) {
		// Fail at startup instead of on the first email a user waits for.
		if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
			throw new IllegalStateException(
					"app.email.provider=smtp requires MAIL_USERNAME and MAIL_PASSWORD to be set");
		}
		this.mailSender = mailSender;
	}

	@Override
	public void sendEmail(String to, String subject, String body) {
		try {
			MimeMessage message = mailSender.createMimeMessage();
			MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
			helper.setTo(to);
			helper.setSubject(subject);
			helper.setText(body, true); // HTML content
			mailSender.send(message);
			log.info("Email sent to {} with subject '{}'", EmailDispatcher.mask(to), subject);
		} catch (Exception e) {
			// EmailDispatcher logs it and retries
			throw new EmailSendException("SMTP send failed: " + e.getMessage(), e);
		}
	}
}