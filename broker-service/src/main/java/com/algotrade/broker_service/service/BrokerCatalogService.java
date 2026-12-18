package com.algotrade.broker_service.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.algotrade.broker_service.dto.BrokerSummary;
import com.algotrade.broker_service.dto.CredentialField;
import com.algotrade.broker_service.entity.BrokerMetadata;
import com.algotrade.broker_service.entity.EntityStatus;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.repository.BrokerMetadataRepository;

import tools.jackson.databind.JsonNode;

/**
 * The brokers users can connect, and the credential form each one needs.
 * <p>
 * Held in memory: read from the database once, then again only after {@link #invalidate()}, which
 * the broker registry calls when a broker's metadata is published or its status changes.
 */
@Service
public class BrokerCatalogService {

	private static final Pattern BROKER_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,49}$");
	private static final int DEFAULT_MAX_LENGTH = 256;

	private final BrokerMetadataRepository repository;
	private volatile Map<String, BrokerSummary> active;

	public BrokerCatalogService(BrokerMetadataRepository repository) {
		this.repository = repository;
	}

	/** Upper-cases and validates a broker code from a URL or request body. */
	public static String normalizeBrokerCode(String brokerCode) {
		String code = brokerCode == null ? "" : brokerCode.trim().toUpperCase(Locale.ROOT);
		if (!BROKER_CODE.matcher(code).matches()) {
			throw new BrokerException(ErrorCode.BROKER_NOT_FOUND, "Unknown broker");
		}
		return code;
	}

	public static boolean isValidBrokerCode(String code) {
		return code != null && BROKER_CODE.matcher(code).matches();
	}

	/** Active brokers, by code. */
	public List<BrokerSummary> listActiveBrokers() {
		return List.copyOf(active().values());
	}

	/** @throws BrokerException BROKER_NOT_FOUND when the broker is unknown or not active */
	public BrokerSummary getActiveBroker(String brokerCode) {
		String code = normalizeBrokerCode(brokerCode);
		BrokerSummary broker = active().get(code);
		if (broker == null) {
			throw BrokerException.builder(ErrorCode.BROKER_NOT_FOUND, "Unknown broker: " + code).brokerCode(code).build();
		}
		return broker;
	}

	/** Forget the in-memory catalog; the next call reads it again. */
	public void invalidate() {
		active = null;
	}

	private Map<String, BrokerSummary> active() {
		Map<String, BrokerSummary> current = active;
		if (current == null) {
			Map<String, BrokerSummary> loaded = new LinkedHashMap<>();
			repository.findByStatus(EntityStatus.ACTIVE).stream()
					.sorted(Comparator.comparing(BrokerMetadata::getBrokerCode))
					.forEach(metadata -> loaded.put(metadata.getBrokerCode(), toSummary(metadata)));
			current = Collections.unmodifiableMap(loaded);
			active = current;
		}
		return current;
	}

	private static BrokerSummary toSummary(BrokerMetadata metadata) {
		return new BrokerSummary(metadata.getBrokerCode(), metadata.getDisplayName(),
				parseFields(metadata.getCredentialFields()));
	}

	public static List<CredentialField> parseFields(JsonNode node) {
		List<CredentialField> fields = new ArrayList<>();
		if (node != null && node.isArray()) {
			for (JsonNode field : node) {
				String name = field.path("name").asString("");
				if (name.isBlank()) {
					continue;
				}
				fields.add(new CredentialField(
						name,
						field.path("label").asString(name),
						field.path("secret").asBoolean(true), // unspecified means secret: fail safe
						field.path("required").asBoolean(true),
						field.path("maxLength").asInt(DEFAULT_MAX_LENGTH)));
			}
		}
		return List.copyOf(fields);
	}
}
