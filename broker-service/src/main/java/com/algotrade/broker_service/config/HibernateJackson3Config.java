package com.algotrade.broker_service.config;

import org.hibernate.cfg.AvailableSettings;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.ObjectMapper;

/**
 * Wires Spring Boot's managed Jackson 3 ObjectMapper into Hibernate's JSON
 * FormatMapper so JPA JSONB columns, Redis caches, and REST controllers share
 * a single serialization engine with zero duplicate mappers.
 *
 * Note: Once Spring Boot upgrades its managed Hibernate ORM to 7.3+ with
 * auto-configured Jackson3JsonFormatMapper, this configuration class can be
 * removed cleanly without touching any entity or service code.
 */
@Configuration
public class HibernateJackson3Config {

	@Bean
	public HibernatePropertiesCustomizer jackson3HibernatePropertiesCustomizer(ObjectMapper objectMapper) {
		return hibernateProperties ->
				hibernateProperties.put(AvailableSettings.JSON_FORMAT_MAPPER, new Jackson3FormatMapper(objectMapper));
	}
}