package com.algotrade.email.template;

import java.util.Optional;

/**
 * Where a service keeps its templates. The starter reads {@code classpath:email-templates/<CODE>.html}
 * unless the service declares its own source bean (auth-service: the email_templates table).
 */
@FunctionalInterface
public interface EmailTemplateSource {

	/** The active template with this code, if any. */
	Optional<EmailTemplate> find(String code);
}
