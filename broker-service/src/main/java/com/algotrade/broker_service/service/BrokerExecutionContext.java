package com.algotrade.broker_service.service;

import java.util.concurrent.Callable;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.security.AuthenticatedUser;

/**
 * Who the current broker operation runs for.
 * <p>
 * HTTP requests get the user from the verified access token. Background work (strategy
 * workers, schedulers, consumers on virtual threads) has no token, so it binds the user
 * explicitly with a Java 25 {@link ScopedValue}:
 *
 * <pre>{@code
 * OrderResponse res = BrokerExecutionContext.callAs(userId,
 *         () -> brokerService.placeOrder("ZERODHA", orderRequest));
 * }</pre>
 */
public final class BrokerExecutionContext {

	private static final ScopedValue<Long> USER_ID = ScopedValue.newInstance();

	private BrokerExecutionContext() {}

	/** Runs a value-returning action on behalf of {@code userId}. */
	public static <T> T callAs(long userId, Callable<T> action) {
		requireValid(userId);
		try {
			return ScopedValue.where(USER_ID, userId).call(action::call);
		} catch (RuntimeException ex) {
			throw ex;
		} catch (Exception ex) {
			throw new BrokerException(ErrorCode.INTERNAL_ERROR, "Execution failed in BrokerExecutionContext", ex);
		}
	}

	/** Runs an action on behalf of {@code userId}. */
	public static void runAs(long userId, Runnable action) {
		requireValid(userId);
		ScopedValue.where(USER_ID, userId).run(action);
	}

	/**
	 * The current user id: the scoped binding if present, otherwise the authenticated request's
	 * user.
	 *
	 * @throws BrokerException AUTHENTICATION_FAILED when there is no user
	 */
	public static long currentUserId() {
		if (USER_ID.isBound()) {
			return USER_ID.get();
		}
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication != null && authentication.isAuthenticated()
				&& authentication.getPrincipal() instanceof AuthenticatedUser user) {
			return user.userId();
		}
		throw new BrokerException(ErrorCode.AUTHENTICATION_FAILED, "No authenticated user found");
	}

	private static void requireValid(long userId) {
		if (userId <= 0) {
			throw new BrokerException(ErrorCode.AUTHENTICATION_FAILED, "Execution context user id must be positive");
		}
	}
}
