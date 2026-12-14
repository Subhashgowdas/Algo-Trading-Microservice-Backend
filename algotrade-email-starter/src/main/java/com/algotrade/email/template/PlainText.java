package com.algotrade.email.template;

import java.util.regex.Pattern;

/** The readable text of an HTML email: the plain-text part, and what mock mode logs. */
public final class PlainText {

	private static final Pattern NON_CONTENT = Pattern.compile("(?is)<(style|script|head)[^>]*>.*?</\\1>");
	private static final Pattern BREAK = Pattern.compile("(?i)<br\\s*/?>|</(p|div|h[1-6]|li|tr)>");
	private static final Pattern TAG = Pattern.compile("<[^>]+>");
	private static final Pattern SPACES = Pattern.compile("[ \\t\\x0B\\f\\r]+");
	private static final Pattern BLANK_LINES = Pattern.compile("\\n\\s*\\n+");

	private PlainText() {
	}

	public static String of(String html) {
		if (html == null) {
			return "";
		}
		String text = NON_CONTENT.matcher(html).replaceAll(" ");
		text = BREAK.matcher(text).replaceAll("\n");
		text = TAG.matcher(text).replaceAll(" ");
		text = unescape(text);
		text = SPACES.matcher(text).replaceAll(" ");
		text = text.lines().map(String::strip).reduce((a, b) -> a + "\n" + b).orElse("");
		return BLANK_LINES.matcher(text).replaceAll("\n\n").strip();
	}

	private static final Pattern ENTITY = Pattern.compile("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);");

	/** The entities HTML emails use; an unknown named one is left as it is. */
	static String unescape(String text) {
		return ENTITY.matcher(text).replaceAll(m -> {
			String e = m.group(1);
			String value = switch (e) {
				case "amp" -> "&";
				case "lt" -> "<";
				case "gt" -> ">";
				case "quot" -> "\"";
				case "apos" -> "'";
				case "nbsp" -> " ";
				default -> e.startsWith("#") ? codePoint(e) : null;
			};
			return java.util.regex.Matcher.quoteReplacement(value != null ? value : m.group());
		});
	}

	private static String codePoint(String e) {
		try {
			int cp = e.startsWith("#x") || e.startsWith("#X") ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1));
			return Character.isValidCodePoint(cp) ? Character.toString(cp) : null;
		} catch (NumberFormatException ex) {
			return null;
		}
	}

	/** On one line, for logs. */
	public static String oneLine(String html) {
		return of(html).replaceAll("\\s+", " ");
	}
}
