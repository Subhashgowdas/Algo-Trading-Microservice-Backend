package com.algotrade.email.template;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal, safe template engine for emails: plain text or HTML with
 * <ul>
 *   <li>{@code {{name}}}: a value</li>
 *   <li>{@code {{#rows}} ... {{/rows}}}: repeated for each row of a list, whose values are found first
 *       (then those around it); for a yes/no value, shown when it is yes</li>
 *   <li>{@code {{^rows}} ... {{/rows}}}: shown when the list is empty, or the value is no</li>
 * </ul>
 * A section tag alone on its line leaves no blank line behind. There is no expression language, so a
 * template stored in the database can never execute code. Every value is escaped for its context:
 * HTML-escaped in bodies, line breaks removed in subjects (header injection). A template that uses a
 * name the caller did not supply fails loudly instead of sending a broken email.
 */
public final class EmailTemplateRenderer {

	private static final Pattern TAG = Pattern.compile("\\{\\{\\s*([#^/]?)\\s*([A-Za-z][A-Za-z0-9_]*)\\s*}}");
	private static final Pattern SECTION_LINE = Pattern.compile(
			"(?m)^[ \\t]*(\\{\\{\\s*[#^/]\\s*[A-Za-z][A-Za-z0-9_]*\\s*}})[ \\t]*\\r?\\n");

	private EmailTemplateRenderer() {
	}

	/** Parses a template once; the result is immutable and safe to cache and share. */
	public static Compiled compile(String template) {
		if (template == null) {
			throw new IllegalArgumentException("Template must not be null");
		}
		String text = SECTION_LINE.matcher(template).replaceAll("$1");
		record Open(String name, boolean inverted, List<Node> around) {}
		Deque<Open> open = new ArrayDeque<>();
		List<Node> nodes = new ArrayList<>();
		Matcher tag = TAG.matcher(text);
		int last = 0;
		while (tag.find()) {
			addLiteral(nodes, text.substring(last, tag.start()));
			last = tag.end();
			String name = tag.group(2);
			switch (tag.group(1)) {
				case "#", "^" -> {
					open.push(new Open(name, "^".equals(tag.group(1)), nodes));
					nodes = new ArrayList<>();
				}
				case "/" -> {
					if (open.isEmpty() || !open.peek().name().equals(name)) {
						throw new IllegalArgumentException("Template closes the section '" + name + "' that is not open here");
					}
					Open section = open.pop();
					section.around().add(new Section(name, section.inverted(), List.copyOf(nodes)));
					nodes = section.around();
				}
				default -> nodes.add(new Value(name));
			}
		}
		addLiteral(nodes, text.substring(last));
		if (!open.isEmpty()) {
			throw new IllegalArgumentException("Template does not close the section '" + open.peek().name() + "'");
		}
		return new Compiled(List.copyOf(nodes));
	}

	private static void addLiteral(List<Node> nodes, String text) {
		if (text.contains("{{")) {
			throw new IllegalArgumentException("Template contains a malformed placeholder");
		}
		if (!text.isEmpty()) {
			nodes.add(new Literal(text));
		}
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

	sealed interface Node {}

	private record Literal(String text) implements Node {}

	private record Value(String name) implements Node {}

	private record Section(String name, boolean inverted, List<Node> body) implements Node {}

	/** The values in reach: a row's own first, then those around it. */
	private record Scope(Map<?, ?> values, Scope around) {

		Object find(String name) {
			for (Scope s = this; s != null; s = s.around()) {
				Object value = s.values().get(name);
				if (value != null) {
					return value;
				}
			}
			throw new IllegalStateException("No value for template placeholder '" + name + "'");
		}
	}

	/** A parsed template. */
	public static final class Compiled {

		private final List<Node> nodes;

		private Compiled(List<Node> nodes) {
			this.nodes = nodes;
		}

		public String render(Map<String, ?> model, UnaryOperator<String> escaper) {
			StringBuilder out = new StringBuilder();
			render(nodes, new Scope(model, null), escaper, out);
			return out.toString();
		}

		/** Every name the template uses, sections included, in order. */
		public Set<String> names() {
			Set<String> names = new LinkedHashSet<>();
			collect(nodes, names);
			return names;
		}

		private static void render(List<Node> nodes, Scope scope, UnaryOperator<String> escaper, StringBuilder out) {
			for (Node node : nodes) {
				switch (node) {
					case Literal literal -> out.append(literal.text());
					case Value value -> out.append(escaper.apply(String.valueOf(scope.find(value.name()))));
					case Section section -> {
						List<Map<?, ?>> rows = rows(section.name(), scope.find(section.name()));
						if (section.inverted() && rows.isEmpty()) {
							render(section.body(), scope, escaper, out);
						} else if (!section.inverted()) {
							rows.forEach(row -> render(section.body(), new Scope(row, scope), escaper, out));
						}
					}
				}
			}
		}

		/** A list's rows; yes is one row with no values of its own, no is none. */
		private static List<Map<?, ?>> rows(String name, Object value) {
			if (value instanceof Boolean yes) {
				return yes ? List.of(Map.of()) : List.of();
			}
			if (value instanceof Collection<?> list && list.stream().allMatch(Map.class::isInstance)) {
				return list.stream().<Map<?, ?>>map(Map.class::cast).toList();
			}
			throw new IllegalStateException("Section '" + name + "' needs a list of rows or a yes/no value");
		}

		private static void collect(List<Node> nodes, Set<String> names) {
			for (Node node : nodes) {
				switch (node) {
					case Literal literal -> {}
					case Value value -> names.add(value.name());
					case Section section -> {
						names.add(section.name());
						collect(section.body(), names);
					}
				}
			}
		}
	}
}
