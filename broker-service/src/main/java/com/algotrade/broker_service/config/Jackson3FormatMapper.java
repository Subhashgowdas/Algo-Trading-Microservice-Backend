package com.algotrade.broker_service.config;

import java.lang.reflect.Type;
import java.util.Objects;

import org.hibernate.type.format.AbstractJsonFormatMapper;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Production Hibernate JSON FormatMapper backed by Spring's Jackson 3 ObjectMapper.
 *
 * Bridges Hibernate 7.2.x (bundled with Spring Boot 4.0.x) with Jackson 3
 * (tools.jackson.*) so JSONB columns map seamlessly to JsonNode and Java records
 * using the exact same ObjectMapper configuration as REST and Redis layers.
 */
public final class Jackson3FormatMapper extends AbstractJsonFormatMapper {

	private final ObjectMapper objectMapper;

	public Jackson3FormatMapper() {
		this(JsonMapper.builder().findAndAddModules().build());
	}

	public Jackson3FormatMapper(ObjectMapper objectMapper) {
		this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
	}

	@Override
	protected <T> T fromString(CharSequence charSequence, Type type) {
		if (charSequence == null) {
			return null;
		}
		return objectMapper.readValue(charSequence.toString(), objectMapper.constructType(type));
	}

	@Override
	protected <T> String toString(T value, Type type) {
		if (value == null) {
			return null;
		}
		return objectMapper.writerFor(objectMapper.constructType(type)).writeValueAsString(value);
	}
}