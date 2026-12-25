package com.algotrade.email.template;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Templates shipped with a service: {@code email-templates/<CODE>.html} on the classpath, the
 * subject in its {@code <title>}, and optionally {@code <CODE>.txt} for the plain-text part.
 */
public final class ClasspathEmailTemplateSource implements EmailTemplateSource {

	private static final Pattern TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
	private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{1,100}");

	private final ClassLoader classLoader;
	private final String folder;

	public ClasspathEmailTemplateSource(ClassLoader classLoader, String folder) {
		this.classLoader = classLoader;
		this.folder = folder.endsWith("/") ? folder : folder + "/";
	}

	@Override
	public Optional<EmailTemplate> find(String code) {
		if (code == null || !CODE.matcher(code).matches()) {
			return Optional.empty();
		}
		return read(code + ".html").map(html -> {
			Matcher title = TITLE.matcher(html);
			if (!title.find()) {
				throw new IllegalArgumentException("Email template " + code + ".html has no <title> (the subject)");
			}
			return new EmailTemplate(title.group(1).strip(), html, read(code + ".txt").orElse(null));
		});
	}

	private Optional<String> read(String name) {
		try (InputStream in = classLoader.getResourceAsStream(folder + name)) {
			return in == null ? Optional.empty() : Optional.of(new String(in.readAllBytes(), StandardCharsets.UTF_8));
		} catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}
}
