package com.algotrade.authservice.service.email;

import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.entity.EntityStatus;
import com.algotrade.authservice.repository.EmailTemplateRepository;
import com.algotrade.email.template.EmailTemplate;
import com.algotrade.email.template.EmailTemplateSource;

/**
 * auth-service keeps its email templates in the email_templates table, so they can be edited
 * without a release. The email starter renders, caches and sends them.
 */
@Component
public class DbEmailTemplateSource implements EmailTemplateSource {

	private final EmailTemplateRepository repository;

	public DbEmailTemplateSource(EmailTemplateRepository repository) {
		this.repository = repository;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<EmailTemplate> find(String code) {
		return repository.findByCodeAndStatus(code, EntityStatus.ACTIVE)
				.map(t -> new EmailTemplate(t.getSubject(), t.getBody(), null));
	}
}
