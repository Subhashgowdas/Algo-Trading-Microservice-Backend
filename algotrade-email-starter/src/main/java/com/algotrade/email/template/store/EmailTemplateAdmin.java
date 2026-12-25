package com.algotrade.email.template.store;

import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

import com.algotrade.email.EmailMessage;
import com.algotrade.email.EmailSender;
import com.algotrade.email.EmailSendException;
import com.algotrade.email.RenderedEmail;
import com.algotrade.email.template.EmailCategory;
import com.algotrade.email.template.EmailTemplate;
import com.algotrade.email.template.EmailTemplateType;
import com.algotrade.email.template.EmailTemplates;

/**
 * Changing the stored templates (admins). A template is checked before it is saved: its placeholders
 * parse and, when the service sends it itself ({@link EmailTemplateType}), it fills from the example
 * values. A template the service sends can be edited, not deleted; a security one cannot be switched
 * off either, for nobody could sign up or reset a password.
 */
public class EmailTemplateAdmin {

	private final JdbcEmailTemplateStore store;
	private final EmailTemplates templates;
	private final EmailSender sender;
	private final Map<String, EmailTemplateType> types;
	private final Clock clock;

	public EmailTemplateAdmin(JdbcEmailTemplateStore store, EmailTemplates templates, EmailSender sender,
			Collection<EmailTemplateType> types, Clock clock) {
		this.store = store;
		this.templates = templates;
		this.sender = sender;
		this.types = types.stream().collect(Collectors.toMap(EmailTemplateType::code, Function.identity()));
		this.clock = clock;
	}

	public List<StoredEmailTemplate> all() {
		return store.all();
	}

	public StoredEmailTemplate get(String code) {
		return store.get(code).orElseThrow(() -> notFound(code));
	}

	/** Whether the service sends this template itself (then it cannot be deleted). */
	public boolean builtIn(String code) {
		return types.containsKey(code);
	}

	/** The names a template the service sends may use, rows' names included; empty for others. */
	public Collection<String> names(String code) {
		TreeSet<String> names = new TreeSet<>();
		if (builtIn(code)) {
			collect(types.get(code).sample(), names);
		}
		return names;
	}

	public StoredEmailTemplate create(StoredEmailTemplate asked, String by) {
		check(asked);
		if (!store.insert(stamped(asked, by))) {
			throw refusal(HttpStatus.CONFLICT, "TEMPLATE_EXISTS", "There is already a template " + asked.code());
		}
		templates.forget(asked.code());
		return get(asked.code());
	}

	public StoredEmailTemplate update(StoredEmailTemplate asked, String by) {
		StoredEmailTemplate stored = get(asked.code());
		check(asked);
		if (builtIn(asked.code()) && asked.category() != stored.category()) {
			throw refusal(HttpStatus.CONFLICT, "TEMPLATE_IN_USE", asked.code() + " is sent by this service as "
					+ stored.category() + ": its category stays.");
		}
		if (!asked.active() && stored.category() == EmailCategory.SECURITY) {
			throw refusal(HttpStatus.CONFLICT, "TEMPLATE_IN_USE", asked.code() + " is a security email: it cannot be switched off.");
		}
		if (!store.update(stamped(asked, by))) {
			throw refusal(HttpStatus.CONFLICT, "TEMPLATE_CHANGED", asked.code() + " was changed since you opened it"
					+ " (version " + get(asked.code()).version() + " now): reload it and make your change again.");
		}
		templates.forget(asked.code());
		return get(asked.code());
	}

	public void delete(String code) {
		if (builtIn(code)) {
			throw refusal(HttpStatus.CONFLICT, "TEMPLATE_IN_USE", code + " is sent by this service: edit it, or switch it off.");
		}
		if (!store.delete(code)) {
			throw notFound(code);
		}
		templates.forget(code);
	}

	/**
	 * What the template would look like.
	 *
	 * @param code  whose example values to use; null with a {@code model}
	 * @param model values to use instead; null: the examples
	 */
	public RenderedEmail preview(String code, EmailTemplate template, Map<String, ?> model) {
		try {
			return EmailTemplates.render(template, model != null ? model
					: code != null && builtIn(code) ? types.get(code).sample() : Map.of());
		} catch (IllegalArgumentException | IllegalStateException e) {
			throw refusal(HttpStatus.BAD_REQUEST, "TEMPLATE_INVALID", e.getMessage());
		}
	}

	/** Sends the stored template, filled with its example values, to {@code to}. @return the provider */
	public String sendTest(String code, String to, Map<String, ?> model) {
		RenderedEmail email = preview(code, get(code).template(), model);
		try {
			return sender.send(EmailMessage.of(to, new RenderedEmail("[Test] " + email.subject(), email.html(), email.text()),
					"TEMPLATE_TEST"));
		} catch (EmailSendException e) {
			throw refusal(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_NOT_SENT", "The test email was not sent: " + e.getMessage());
		}
	}

	private void check(StoredEmailTemplate asked) {
		if (builtIn(asked.code())) {
			preview(asked.code(), asked.template(), null);
			return;
		}
		try {
			EmailTemplates.check(asked.template());
		} catch (IllegalArgumentException e) {
			throw refusal(HttpStatus.BAD_REQUEST, "TEMPLATE_INVALID", e.getMessage());
		}
	}

	private StoredEmailTemplate stamped(StoredEmailTemplate t, String by) {
		return new StoredEmailTemplate(t.code(), t.category(), t.description(), t.subject(), t.html(), t.text(), t.active(),
				t.version(), by, clock.instant());
	}

	private static void collect(Map<?, ?> values, Collection<String> names) {
		values.forEach((name, value) -> {
			names.add(String.valueOf(name));
			if (value instanceof Collection<?> rows) {
				rows.stream().filter(Map.class::isInstance).map(Map.class::cast).forEach(row -> collect(row, names));
			}
		});
	}

	private static ErrorResponseException notFound(String code) {
		return refusal(HttpStatus.NOT_FOUND, "TEMPLATE_NOT_FOUND", "No email template " + code);
	}

	private static ErrorResponseException refusal(HttpStatus status, String code, String detail) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		problem.setProperty("code", code);
		return new ErrorResponseException(status, problem, null);
	}
}
