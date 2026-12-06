package com.algotrade.broker_service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Full application start against a real PostgreSQL and Redis (schema validated by Hibernate).
 * Runs only when the environment provides them, e.g. BROKER_DB_PASSWORD,
 * CREDENTIALS_ENCRYPTION_KEY and JWT_PUBLIC_KEY_PATH; skipped otherwise.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "BROKER_DB_PASSWORD", matches = ".+")
class BrokerServiceApplicationTests {

	@Test
	void contextLoads() {
	}
}
