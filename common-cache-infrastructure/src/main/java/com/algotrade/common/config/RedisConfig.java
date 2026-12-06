package com.algotrade.common.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

@Configuration
public class RedisConfig {

	/**
	 * Values are JSON (Jackson 3, the version Spring Boot 4 uses). Type information in the JSON is
	 * only honoured for JDK value types and AlgoTrade classes, so a value written to Redis by
	 * someone else cannot make the service instantiate arbitrary classes.
	 */
	@Bean
	public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
		BasicPolymorphicTypeValidator allowedTypes = BasicPolymorphicTypeValidator.builder()
				.allowIfSubType("java.lang.")
				.allowIfSubType("java.util.")
				.allowIfSubType("java.time.")
				.allowIfSubType("java.math.")
				.allowIfSubType("com.algotrade.")
				.build();

		RedisTemplate<String, Object> template = new RedisTemplate<>();
		template.setConnectionFactory(connectionFactory);
		template.setKeySerializer(new StringRedisSerializer());
		template.setValueSerializer(GenericJacksonJsonRedisSerializer.builder().enableDefaultTyping(allowedTypes).build());
		template.afterPropertiesSet();
		return template;
	}
}
