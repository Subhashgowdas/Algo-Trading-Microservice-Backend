package com.algotrade.broker_service.model;

import java.util.Collections;
import java.util.Locale;
import java.util.Map;

import com.algotrade.broker_service.brokerAdapter.BrokerAdapter;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Immutable holder for decrypted broker credentials.
 *
 * Created by {@code CredentialService} after decryption and passed per-call
 * to every {@link BrokerAdapter} method so adapters remain strictly stateless.
 *
 * Security: {@link #toString()} intentionally redacts all sensitive secrets
 * (apiSecret, authSecret, accessToken, extras) so they can never leak into
 * logs, metrics, or exception stack traces.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BrokerCredentials(

		/** Standardised uppercase broker name (e.g., ZERODHA, UPSTOX, DHAN) */
		String brokerName,

		/** Platform user identifier (email/UUID) or user's client ID */
		String userId,

		/** Decrypted API key */
		String apiKey,

		/** Decrypted API secret */
		String apiSecret,

		/** Optional TOTP Secret or PIN for headless/automated login flows */
		String authSecret,

		/** OAuth redirect URL */
		String redirectUrl,

		/** OAuth access token (may be null before daily OAuth login) */
		String accessToken,

		/** OAuth access token expiry in epoch milliseconds */
		Long accessTokenExpiry,

		/** Broker-specific extra fields (e.g., brokerClientId/UCC), never null, unmodifiable */
		Map<String, String> extras

) {

	public static final String EXTRA_BROKER_CLIENT_ID = "brokerClientId";

	/**
	 * Canonical constructor normalizes brokerName and guarantees an immutable extras map.
	 */
	public BrokerCredentials {
		brokerName = (brokerName == null) ? null : brokerName.trim().toUpperCase(Locale.ROOT);
		extras = (extras == null || extras.isEmpty()) ? Collections.emptyMap() : Map.copyOf(extras);
	}

	/**
	 * Convenience factory for the common case where core fields are needed.
	 */
	public static BrokerCredentials of(String brokerName, String userId, String apiKey, String apiSecret) {
		return new BrokerCredentials(brokerName, userId, apiKey, apiSecret, null, null, null, null, null);
	}

	/**
	 * Returns true if an access token is present and not within the clock-skew expiry window.
	 */
	public boolean hasValidAccessToken(long clockSkewBufferMs) {
		return accessToken != null
				&& !accessToken.isBlank()
				&& accessTokenExpiry != null
				&& accessTokenExpiry > (System.currentTimeMillis() + clockSkewBufferMs);
	}

	/**
	 * Returns the broker-issued client ID (UCC) from extras if present, otherwise null.
	 */
	public String brokerClientId() {
		return extras.get(EXTRA_BROKER_CLIENT_ID);
	}

	@Override
	public String toString() {
		return "BrokerCredentials[brokerName=" + brokerName
				+ ", userId=" + maskIdentifier(userId)
				+ ", apiKey=" + maskKey(apiKey)
				+ ", apiSecret=[REDACTED]"
				+ ", authSecret=" + (authSecret != null ? "[REDACTED]" : "null")
				+ ", redirectUrl=" + redirectUrl
				+ ", accessToken=" + (accessToken != null && !accessToken.isBlank() ? "[REDACTED]" : "null")
				+ ", accessTokenExpiry=" + accessTokenExpiry
				+ ", extrasKeys=" + extras.keySet()
				+ "]";
	}

	private static String maskKey(String key) {
		if (key == null || key.isBlank()) {
			return "null";
		}
		if (key.length() <= 4) {
			return "****";
		}
		return "****" + key.substring(key.length() - 4);
	}

	private static String maskIdentifier(String id) {
		if (id == null || id.isBlank()) {
			return "null";
		}
		int atIdx = id.indexOf('@');
		if (atIdx > 1) {
			return id.charAt(0) + "***" + id.substring(atIdx);
		}
		return id.length() <= 3 ? "***" : id.substring(0, 2) + "***";
	}
}