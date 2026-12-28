package com.algotrade.brokerservice.admin;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.algotrade.brokerservice.admin.AdminDtos.Problem;
import com.algotrade.brokerservice.broker.BrokerLoginConfig;
import com.algotrade.brokerservice.entity.EntityStatus;
import com.algotrade.brokerservice.service.BrokerCatalogService;

import tools.jackson.databind.JsonNode;

/**
 * Checks a broker metadata document before it can be published: every part, with the path of each
 * problem, and then the {@link BrokerLoginConfig} the broker's login will read from it. Nothing reaches
 * the database or the caches unless this passes.
 */
public final class BrokerMetadataValidator {

	private static final Set<EntityStatus> PUBLISHABLE = Set.of(EntityStatus.ACTIVE, EntityStatus.INACTIVE);
	private static final Pattern FIELD_NAME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]{0,49}$");
	private static final int MAX_FIELD_LENGTH = 4096;

	private BrokerMetadataValidator() {}

	public static List<Problem> validate(BrokerMetadataDocument doc) {
		List<Problem> problems = new ArrayList<>();
		if (doc == null) {
			problems.add(new Problem("$", "Document is missing"));
			return problems;
		}
		if (!BrokerCatalogService.isValidBrokerCode(doc.brokerCode())) {
			problems.add(new Problem("brokerCode", "Upper-case letters, digits and _, 2 to 50 characters, starting with a letter"));
		}
		text(problems, "displayName", doc.displayName(), 100);
		url(problems, "baseUrl", doc.baseUrl());
		url(problems, "authUrl", doc.authUrl());
		if (doc.status() == null || !PUBLISHABLE.contains(doc.status())) {
			problems.add(new Problem("status", "Must be ACTIVE or INACTIVE"));
		}
		credentialFields(problems, doc.credentialFields());

		if (problems.isEmpty()) {
			try {
				new BrokerLoginConfig(doc.brokerCode(), doc.baseUrl(), doc.authUrl(), 0);
			} catch (RuntimeException ex) {
				problems.add(new Problem("$", "The broker's login could not read it: " + ex.getMessage()));
			}
		}
		return problems;
	}

	private static void text(List<Problem> problems, String path, String value, int max) {
		if (value == null || value.isBlank()) {
			problems.add(new Problem(path, "Required"));
		} else if (value.trim().length() > max) {
			problems.add(new Problem(path, "At most " + max + " characters"));
		}
	}

	private static void url(List<Problem> problems, String path, String value) {
		if (value == null || value.isBlank()) {
			problems.add(new Problem(path, "Required"));
			return;
		}
		if (value.length() > 255) {
			problems.add(new Problem(path, "At most 255 characters"));
			return;
		}
		try {
			URI uri = URI.create(value.trim());
			String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
			boolean local = "localhost".equalsIgnoreCase(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
			if (uri.getHost() == null || !("https".equals(scheme) || ("http".equals(scheme) && local))) {
				problems.add(new Problem(path, "Must be an https:// address"));
			}
		} catch (IllegalArgumentException ex) {
			problems.add(new Problem(path, "Not a valid address"));
		}
	}

	private static void credentialFields(List<Problem> problems, JsonNode fields) {
		if (fields == null || !fields.isArray() || fields.isEmpty()) {
			problems.add(new Problem("credentialFields", "Must be a non-empty list of fields"));
			return;
		}
		Set<String> names = new HashSet<>();
		for (int i = 0; i < fields.size(); i++) {
			JsonNode field = fields.get(i);
			String path = "credentialFields[" + i + "]";
			if (!field.isObject()) {
				problems.add(new Problem(path, "Must be an object"));
				continue;
			}
			String name = field.path("name").asString("");
			if (!FIELD_NAME.matcher(name).matches()) {
				problems.add(new Problem(path + ".name", "Letters, digits and _, starting with a letter"));
			} else if (!names.add(name)) {
				problems.add(new Problem(path + ".name", "Duplicate field " + name));
			}
			if (field.path("label").asString("").isBlank()) {
				problems.add(new Problem(path + ".label", "Required"));
			}
			for (String flag : List.of("secret", "required")) {
				if (field.has(flag) && !field.get(flag).isBoolean()) {
					problems.add(new Problem(path + "." + flag, "Must be true or false"));
				}
			}
			if (field.has("maxLength")) {
				JsonNode max = field.get("maxLength");
				if (!max.isIntegralNumber() || max.asInt() < 1 || max.asInt() > MAX_FIELD_LENGTH) {
					problems.add(new Problem(path + ".maxLength", "Must be a whole number from 1 to " + MAX_FIELD_LENGTH));
				}
			}
		}
		if (!names.contains("apiKey")) {
			problems.add(new Problem("credentialFields", "Must include apiKey (every broker login needs it)"));
		}
	}
}
