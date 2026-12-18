package com.algotrade.orderservice.broker.zerodha;

/**
 * A user's Kite Connect login for the day: the app's API key and the access token from the
 * broker login. Never logged: {@link #toString()} hides the token.
 */
public record KiteSession(String apiKey, String accessToken) {

	public KiteSession {
		if (apiKey == null || apiKey.isBlank() || accessToken == null || accessToken.isBlank()) {
			throw new IllegalArgumentException("A Kite session needs an API key and an access token");
		}
	}

	String authorization() {
		return "token " + apiKey + ":" + accessToken;
	}

	@Override
	public String toString() {
		return "KiteSession[apiKey=" + apiKey + ", accessToken=***]";
	}
}
