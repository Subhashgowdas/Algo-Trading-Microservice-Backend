package com.algotrade.authservice.service.email;

import java.util.Map;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.email.template.EmailTemplateType;

/**
 * The emails auth-service sends, with example values. Their templates are rows of {@code email_templates},
 * edited through the email starter's admin API ({@code /api/admin/email-templates}). They stay here, not in
 * notification-service: a sign-in code must reach its user whatever else is down.
 */
@Configuration
public class EmailTypes {

	@Bean
	EmailTemplateType registrationCode() {
		return new EmailTemplateType("REG_OTP", Map.of("otp", "123456", "expiryMinutes", 10));
	}

	@Bean
	EmailTemplateType passwordResetCode() {
		return new EmailTemplateType("RESET_PWD", Map.of("token", "123456", "expiryMinutes", 10));
	}

	@Bean
	EmailTemplateType accountExists() {
		return new EmailTemplateType("ACCOUNT_EXISTS", Map.of());
	}

	@Bean
	EmailTemplateType passwordChanged() {
		return new EmailTemplateType(AccountEmails.PASSWORD_CHANGED, Map.of());
	}
}
