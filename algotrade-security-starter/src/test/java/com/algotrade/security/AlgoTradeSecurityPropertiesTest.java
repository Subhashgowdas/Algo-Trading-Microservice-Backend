package com.algotrade.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;

class AlgoTradeSecurityPropertiesTest {

	private static final ValidatorFactory VALIDATION = Validation.buildDefaultValidatorFactory();

	@AfterAll
	static void close() {
		VALIDATION.close();
	}

	@ParameterizedTest
	@ValueSource(strings = { "http://localhost:3000", "https://app.example.com", "https://app.example.com:8443",
			"http://127.0.0.1:5173", "http://[::1]:3000" })
	void realOriginsAreAccepted(String origin) {
		assertThat(violations(origin)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "${CORS_ALLOWED_ORIGINS}", "https://app.example.com/", "https://app.example.com/path",
			"app.example.com", "ftp://app.example.com", "*", "" })
	void anythingElseIsRejected(String origin) {
		assertThat(violations(origin)).singleElement()
				.satisfies(v -> assertThat(v.getPropertyPath().toString()).startsWith("cors.allowedOrigins[0]"));
	}

	private static Set<ConstraintViolation<AlgoTradeSecurityProperties>> violations(String origin) {
		AlgoTradeSecurityProperties properties = new AlgoTradeSecurityProperties();
		properties.getJwt().setIssuer("algotrade-auth-service");
		properties.getJwt().setAudience("broker-service");
		properties.getCors().setAllowedOrigins(List.of(origin));
		return VALIDATION.getValidator().validate(properties);
	}
}
