package com.algotrade.email.template.store;

import java.net.URI;
import java.security.Principal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.email.RenderedEmail;
import com.algotrade.email.template.EmailCategory;
import com.algotrade.email.template.EmailTemplate;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The email templates of this service, for admins: list, read, create, change, delete, preview and send
 * a test. The service's own security rules say who may ({@code /api/admin/email-templates/**}).
 */
@RestController
@RequestMapping(EmailTemplateAdminController.PATH)
public class EmailTemplateAdminController {

	public static final String PATH = "/api/admin/email-templates";
	static final int MAX_BODY = 200_000;

	/** @param builtIn sent by the service itself: can be edited, not deleted. {@code names}: what it may use */
	public record TemplateSummary(String code, EmailCategory category, String description, String subject, boolean active,
			boolean builtIn, Collection<String> names, int version, String updatedBy, Instant updatedAt) {}

	public record TemplateView(TemplateSummary summary, String html, String text) {}

	public record TemplateContent(
			@NotNull EmailCategory category,
			@Size(max = 300) String description,
			@NotBlank @Size(max = 200) @Pattern(regexp = "[^\\r\\n]*", message = "must be one line") String subject,
			@NotBlank @Size(max = MAX_BODY) String html,
			@Size(max = MAX_BODY) String text,
			boolean active) {

		StoredEmailTemplate as(String code, int version) {
			return new StoredEmailTemplate(code, category, description == null ? "" : description.trim(), subject.trim(), html,
					text == null || text.isBlank() ? null : text, active, version, null, null);
		}
	}

	public record NewTemplate(
			@NotNull @Pattern(regexp = "[A-Z][A-Z0-9_]{1,99}", message = "is 2-100 capital letters, digits or _") String code,
			@NotNull @Valid TemplateContent content) {}

	/** @param version the version the edit was made on; when it is no longer the stored one: 409 TEMPLATE_CHANGED */
	public record TemplateChange(@NotNull Integer version, @NotNull @Valid TemplateContent content) {}

	/** @param model null: the example values of {@code code} */
	public record PreviewRequest(String code, @NotBlank String subject, @NotBlank @Size(max = MAX_BODY) String html,
			@Size(max = MAX_BODY) String text, Map<String, Object> model) {}

	public record TestRequest(@NotBlank @Email String to, Map<String, Object> model) {}

	public record TestSent(String to, String provider) {}

	private final EmailTemplateAdmin admin;

	public EmailTemplateAdminController(EmailTemplateAdmin admin) {
		this.admin = admin;
	}

	@GetMapping
	public List<TemplateSummary> list() {
		return admin.all().stream().map(this::summary).toList();
	}

	@GetMapping("/{code}")
	public TemplateView get(@PathVariable String code) {
		return view(admin.get(code));
	}

	@PostMapping
	public ResponseEntity<TemplateView> create(@Valid @RequestBody NewTemplate body, Principal user) {
		StoredEmailTemplate created = admin.create(body.content().as(body.code(), 1), user.getName());
		return ResponseEntity.created(URI.create(PATH + "/" + created.code())).body(view(created));
	}

	@PutMapping("/{code}")
	public TemplateView update(@PathVariable String code, @Valid @RequestBody TemplateChange body, Principal user) {
		return view(admin.update(body.content().as(code, body.version()), user.getName()));
	}

	@DeleteMapping("/{code}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@PathVariable String code) {
		admin.delete(code);
	}

	@PostMapping("/preview")
	public RenderedEmail preview(@Valid @RequestBody PreviewRequest body) {
		return admin.preview(body.code(), new EmailTemplate(body.subject(), body.html(), body.text()), body.model());
	}

	@PostMapping("/{code}/test")
	public TestSent test(@PathVariable String code, @Valid @RequestBody TestRequest body) {
		return new TestSent(body.to(), admin.sendTest(code, body.to(), body.model()));
	}

	private TemplateView view(StoredEmailTemplate t) {
		return new TemplateView(summary(t), t.html(), t.text());
	}

	private TemplateSummary summary(StoredEmailTemplate t) {
		return new TemplateSummary(t.code(), t.category(), t.description(), t.subject(), t.active(), admin.builtIn(t.code()),
				admin.names(t.code()), t.version(), t.updatedBy(), t.updatedAt());
	}
}
