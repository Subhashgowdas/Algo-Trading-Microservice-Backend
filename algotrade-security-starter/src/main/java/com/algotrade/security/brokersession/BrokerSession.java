package com.algotrade.security.brokersession;

/**
 * A user's broker login for the day: the app's API key and the access token from the broker login.
 * Never logged: {@link #toString()} hides the token.
 */
public record BrokerSession(String apiKey, String accessToken) {

	public BrokerSession {
		if (apiKey == null || apiKey.isBlank() || accessToken == null || accessToken.isBlank()) {
			throw new IllegalArgumentException("A broker session needs an API key and an access token");
		}
	}

	/** The broker's Authorization header, from its format, e.g. {@code token {apiKey}:{accessToken}} (Kite). */
	public String authorization(String format) {
		return format.replace("{apiKey}", apiKey).replace("{accessToken}", accessToken);
	}

	@Override
	public String toString() {
		return "BrokerSession[apiKey=" + apiKey + ", accessToken=***]";
	}
}
