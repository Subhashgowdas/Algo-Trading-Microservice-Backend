package com.algotrade.email.template;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.algotrade.email.RenderedEmail;

/**
 * Fills templates from the service's {@link EmailTemplateSource}. Each template is parsed once and
 * kept for {@code algotrade.email.template-cache-ttl}, so an edited template takes effect without a
 * restart and sending does not read the store every time. Values are escaped for where they go
 * (HTML body, plain text, one-line subject); a missing value fails before anything is sent.
 */
public final class EmailTemplates {

	private final EmailTemplateSource source;
	private final Duration cacheTtl;
	private final Clock clock;
	private final Map<String, Cached> cache = new ConcurrentHashMap<>();

	public EmailTemplates(EmailTemplateSource source, Duration cacheTtl, Clock clock) {
		this.source = source;
		this.cacheTtl = cacheTtl;
		this.clock = clock;
	}

	/**
	 * @param code  template code (REG_OTP, RESET_PWD, ...)
	 * @param model values for its {{placeholders}}
	 * @throws IllegalArgumentException no such template, or a malformed one
	 * @throws IllegalStateException    the template uses a value missing from the model
	 */
	public RenderedEmail render(String code, Map<String, ?> model) {
		return load(code).render(model);
	}

	/** Fills a template that is not stored (yet): how one is checked and previewed. Same exceptions. */
	public static RenderedEmail render(EmailTemplate template, Map<String, ?> model) {
		return Compiled.of(template).render(model);
	}

	/** Parses every part. @throws IllegalArgumentException malformed */
	public static void check(EmailTemplate template) {
		Compiled.of(template);
	}

	/** Reads the template again at its next use: it was just changed. */
	public void forget(String code) {
		cache.remove(code);
	}

	private Compiled load(String code) {
		Instant now = clock.instant();
		Cached cached = cache.get(code);
		if (cached != null && cached.expiresAt().isAfter(now)) {
			return cached.template();
		}
		EmailTemplate template = source.find(code)
				.orElseThrow(() -> new IllegalArgumentException("Email template not found: " + code));
		Compiled fresh = Compiled.of(template);
		cache.put(code, new Cached(fresh, now.plus(cacheTtl)));
		return fresh;
	}

	private record Cached(Compiled template, Instant expiresAt) {}

	private record Compiled(EmailTemplateRenderer.Compiled subject, EmailTemplateRenderer.Compiled html,
			EmailTemplateRenderer.Compiled text) {

		static Compiled of(EmailTemplate template) {
			return new Compiled(EmailTemplateRenderer.compile(template.subject()),
					EmailTemplateRenderer.compile(template.html()),
					template.text() == null || template.text().isBlank() ? null : EmailTemplateRenderer.compile(template.text()));
		}

		RenderedEmail render(Map<String, ?> model) {
			return new RenderedEmail(subject.render(model, EmailTemplateRenderer::escapeHeader),
					html.render(model, EmailTemplateRenderer::escapeHtml),
					text == null ? null : text.render(model, value -> value));
		}
	}
}
