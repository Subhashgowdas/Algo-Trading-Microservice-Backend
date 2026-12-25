package com.algotrade.notification.preferences;

import java.util.List;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;

import com.algotrade.email.template.EmailCategory;
import com.algotrade.email.template.store.JdbcEmailTemplateStore;
import com.algotrade.email.template.store.StoredEmailTemplate;
import com.algotrade.security.AuthenticatedUser;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** A user's own choice of the emails they get, made signed in or from the link in an email. */
@RestController
@RequestMapping("/api/notifications")
public class PreferenceController {

	public record PreferenceView(String code, EmailCategory category, String description, boolean enabled) {}

	public record PreferenceChange(@NotNull Boolean enabled) {}

	private final Preferences preferences;
	private final UnsubscribeLinks links;
	private final JdbcEmailTemplateStore templates;

	PreferenceController(Preferences preferences, UnsubscribeLinks links, JdbcEmailTemplateStore templates) {
		this.preferences = preferences;
		this.links = links;
		this.templates = templates;
	}

	/** Every kind of email that can be turned off. */
	@GetMapping("/preferences")
	public List<PreferenceView> all(@AuthenticationPrincipal AuthenticatedUser user) {
		Set<String> off = preferences.turnedOff(user.userId());
		return templates.all().stream().filter(t -> t.active() && t.category().optional())
				.map(t -> new PreferenceView(t.code(), t.category(), t.description(), !off.contains(t.code()))).toList();
	}

	@PutMapping("/preferences/{code}")
	public PreferenceView set(@PathVariable String code, @Valid @RequestBody PreferenceChange change,
			@AuthenticationPrincipal AuthenticatedUser user) {
		StoredEmailTemplate template = templates.get(code).filter(t -> t.category().optional())
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No email of this kind can be turned off: " + code));
		preferences.set(user.userId(), template.code(), change.enabled());
		return new PreferenceView(template.code(), template.category(), template.description(), change.enabled());
	}

	/** The page behind the link: it only asks, since mail scanners open links too. */
	@Hidden
	@GetMapping(path = "/unsubscribe", produces = MediaType.TEXT_HTML_VALUE)
	public ResponseEntity<String> ask(@RequestParam long user, @RequestParam String kind, @RequestParam String signature) {
		if (!links.valid(user, kind, signature)) {
			return page(HttpStatus.BAD_REQUEST, "This link is not valid", "Turn emails on and off in AlgoTrade instead.");
		}
		return page(HttpStatus.OK, "Turn these emails off?", what(kind)
				+ "<form method=\"post\"><button type=\"submit\">Turn off</button></form>");
	}

	/** The button of that page, and the one-click unsubscribe of mail programs. */
	@Hidden
	@PostMapping(path = "/unsubscribe", produces = MediaType.TEXT_HTML_VALUE)
	public ResponseEntity<String> turnOff(@RequestParam long user, @RequestParam String kind, @RequestParam String signature) {
		if (!links.valid(user, kind, signature)) {
			return page(HttpStatus.BAD_REQUEST, "This link is not valid", "Turn emails on and off in AlgoTrade instead.");
		}
		preferences.set(user, kind, false);
		return page(HttpStatus.OK, "Done", "You get no more of these emails. Turn them on again in AlgoTrade at any time.");
	}

	private String what(String kind) {
		return templates.get(kind).map(StoredEmailTemplate::description).map(HtmlUtils::htmlEscape).orElse("");
	}

	private static ResponseEntity<String> page(HttpStatus status, String title, String body) {
		return ResponseEntity.status(status).contentType(MediaType.TEXT_HTML).body("""
				<!DOCTYPE html>
				<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>%1$s</title></head>
				<body style="font-family:sans-serif;max-width:32rem;margin:4rem auto;padding:0 1rem"><h1>%1$s</h1><p>%2$s</p></body></html>
				""".formatted(title, body));
	}
}
