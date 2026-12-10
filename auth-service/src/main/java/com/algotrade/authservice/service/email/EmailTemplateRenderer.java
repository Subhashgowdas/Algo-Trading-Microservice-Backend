package com.algotrade.authservice.service.email;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal, safe template engine for transactional emails.
 * <p>
 * Templates contain plain text or HTML with {@code {{name}}} placeholders. There is no expression
 * language, so a template stored in the database can never execute code. Every value is escaped
 * for its context: HTML-escaped in bodies, line breaks removed in subjects (header injection).
 * A template that uses a placeholder the caller did not supply fails loudly instead of sending a
 * broken email.
 */
public final class EmailTemplateRenderer {

	private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([A-Za-z][A-Za-z0-9_]*)\\s*}}");

	private EmailTemplateRenderer() {
	}

	/** Parses a template once; the result is immutable and safe to cache and share. */
	public static Compiled compile(String template) {
		if (template == null) {
			throw new IllegalArgumentException("Template must not be null");
		}
		List<String> literals = new ArrayList<>();
		List<String> names = new ArrayList<>();
		Matcher matcher = PLACEHOLDER.matcher(template);
		int last = 0;
		while (matcher.find()) {
			literals.add(template.substring(last, matcher.start()));
			names.add(matcher.group(1));
			last = matcher.end();
		}
		String tail = template.substring(last);
		if (tail.contains("{{") || literals.stream().anyMatch(l -> l.contains("{{"))) {
			throw new IllegalArgumentException("Template contains a malformed placeholder");
		}
		literals.add(tail);
		return new Compiled(List.copyOf(literals), List.copyOf(names));
	}

	/** HTML escaping for values placed in an HTML body. */
	public static String escapeHtml(String value) {
		StringBuilder out = new StringBuilder(value.length() + 16);
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '&' -> out.append("&amp;");
				case '<' -> out.append("&lt;");
				case '>' -> out.append("&gt;");
				case '"' -> out.append("&quot;");
				case '\'' -> out.append("&#39;");
				default -> out.append(c);
			}
		}
		return out.toString();
	}

	/** Values placed in a subject line: no line breaks, so no extra mail headers. */
	public static String escapeHeader(String value) {
		return value.replaceAll("[\\r\\n]+", " ");
	}

	/** A parsed template: literal text interleaved with placeholder names. */
	public record Compiled(List<String> literals, List<String> placeholders) {

		/** The distinct placeholder names, in order of first use. */
		public Set<String> placeholderNames() {
			return new LinkedHashSet<>(placeholders);
		}

		public String render(Map<String, ?> model, UnaryOperator<String> escaper) {
			StringBuilder out = new StringBuilder();
			for (int i = 0; i < placeholders.size(); i++) {
				out.append(literals.get(i));
				String name = placeholders.get(i);
				Object value = model.get(name);
				if (value == null) {
					throw new IllegalStateException("No value for template placeholder '" + name + "'");
				}
				out.append(escaper.apply(String.valueOf(value)));
			}
			out.append(literals.getLast());
			return out.toString();
		}
	}
}
