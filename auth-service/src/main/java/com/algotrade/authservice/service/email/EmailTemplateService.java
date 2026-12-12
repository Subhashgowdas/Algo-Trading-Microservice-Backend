package com.algotrade.authservice.service.email;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.algotrade.authservice.entity.EmailTemplate;
import com.algotrade.authservice.entity.EntityStatus;
import com.algotrade.authservice.repository.EmailTemplateRepository;

/**
 * Renders the email templates stored in {@code email_templates}.
 * <p>
 * Templates are parsed once and cached for {@code app.email.template-cache-ttl} (default 5 minutes),
 * so a template edited in the database takes effect without a restart and sending an email does
 * not hit the database every time.
 */
@Service
public class EmailTemplateService {

	private final EmailTemplateRepository repository;
	private final Duration cacheTtl;
	private final Clock clock;
	private final Map<String, CachedTemplate> cache = new ConcurrentHashMap<>();

	@Autowired
	public EmailTemplateService(EmailTemplateRepository repository,
			@Value("${app.email.template-cache-ttl:5m}") Duration cacheTtl) {
		this(repository, cacheTtl, Clock.systemUTC());
	}

	EmailTemplateService(EmailTemplateRepository repository, Duration cacheTtl, Clock clock) {
		this.repository = repository;
		this.cacheTtl = cacheTtl;
		this.clock = clock;
	}

	/**
	 * Renders an active template.
	 *
	 * @param code  template code (REG_OTP, RESET_PWD, ...)
	 * @param model values for the template's {{placeholders}}
	 * @throws IllegalArgumentException if no active template has this code
	 * @throws IllegalStateException    if the template uses a placeholder missing from the model
	 */
	public RenderedEmail render(String code, Map<String, ?> model) {
		CachedTemplate template = load(code);
		return new RenderedEmail(
				template.subject().render(model, EmailTemplateRenderer::escapeHeader),
				template.body().render(model, EmailTemplateRenderer::escapeHtml));
	}

	private CachedTemplate load(String code) {
		Instant now = clock.instant();
		CachedTemplate cached = cache.get(code);
		if (cached != null && cached.expiresAt().isAfter(now)) {
			return cached;
		}
		EmailTemplate entity = repository.findByCodeAndStatus(code, EntityStatus.ACTIVE)
				.orElseThrow(() -> new IllegalArgumentException("Email template not found: " + code));
		CachedTemplate fresh = new CachedTemplate(
				EmailTemplateRenderer.compile(entity.getSubject()),
				EmailTemplateRenderer.compile(entity.getBody()),
				now.plus(cacheTtl));
		cache.put(code, fresh);
		return fresh;
	}

	public record RenderedEmail(String subject, String body) {}

	private record CachedTemplate(EmailTemplateRenderer.Compiled subject, EmailTemplateRenderer.Compiled body,
			Instant expiresAt) {}
}
