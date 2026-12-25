package com.algotrade.brokerservice.broker;

import java.time.Instant;

/**
 * A session the broker issued at login.
 *
 * @param accessToken the day's token; never logged
 * @param expiresAt   when the broker said it ends; null if it did not say (its {@link BrokerLogin#sessionEndsAt}
 *                    rule then decides)
 */
public record BrokerSession(String accessToken, Instant expiresAt) {

	@Override
	public String toString() {
		return "BrokerSession[accessToken=********, expiresAt=" + expiresAt + "]";
	}
}
