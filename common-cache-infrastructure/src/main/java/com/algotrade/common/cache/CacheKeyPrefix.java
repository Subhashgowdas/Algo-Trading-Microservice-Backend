package com.algotrade.common.cache;

/** Redis key prefixes shared across services. */
public final class CacheKeyPrefix {
	private CacheKeyPrefix() {}

	public static final String AUTH_OTP = "auth:otp:";
	public static final String AUTH_RESET_OTP = "auth:reset:otp:";
}
