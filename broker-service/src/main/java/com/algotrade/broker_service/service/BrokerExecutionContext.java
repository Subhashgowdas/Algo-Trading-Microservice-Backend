package com.algotrade.broker_service.service;

import java.util.Locale;
import java.util.concurrent.Callable;

import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;

/**
 * Java 25 {@link ScopedValue}-based execution context for {@code broker-service}.
 *
 * Allows background strategy workers, Kafka consumers, and scheduled jobs
 * running on Virtual Threads to execute {@link BrokerService} calls on behalf
 * of a user without requiring an HTTP JWT in {@code SecurityContextHolder}:
 *
 * <pre>{@code
 * OrderResponse res = BrokerExecutionContext.callAs(
 *         "trader@example.com",
 *         () -> brokerService.placeOrder("ZERODHA", orderRequest));
 * }</pre>
 */
public final class BrokerExecutionContext {

	private static final ScopedValue<String> USER_EMAIL = ScopedValue.newInstance();

	private BrokerExecutionContext() {}

	/**
	 * Executes a value-returning broker action bound to the given user email.
	 */
	public static <T> T callAs(String userEmail, Callable<T> action) {
		String normalized = normalize(userEmail);
		try {
			return ScopedValue.where(USER_EMAIL, normalized).call(action::call);
		} catch (RuntimeException ex) {
			throw ex;
		} catch (Exception ex) {
			throw new BrokerException(ErrorCode.INTERNAL_ERROR, "Execution failed in BrokerExecutionContext", ex);
		}
	}

	/**
	 * Executes a void broker action bound to the given user email.
	 */
	public static void runAs(String userEmail, Runnable action) {
		ScopedValue.where(USER_EMAIL, normalize(userEmail)).run(action);
	}

	/**
	 * Returns the bound user email if inside a {@link #callAs}/{@link #runAs} scope, or null otherwise.
	 */
	public static String currentUserEmailOrNull() {
		return USER_EMAIL.isBound() ? USER_EMAIL.get() : null;
	}

	private static String normalize(String userEmail) {
		if (userEmail == null || userEmail.isBlank()) {
			throw new BrokerException(ErrorCode.AUTHENTICATION_FAILED, "Execution context user email must not be blank");
		}
		return userEmail.trim().toLowerCase(Locale.ROOT);
	}
}