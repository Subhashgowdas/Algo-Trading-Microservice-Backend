package com.algotrade.broker_service.dto;

import java.time.Instant;
import java.util.Map;

/**
 * A user's broker account as the client may see it: no secrets, only masked hints
 * (e.g. {@code {"apiKey": "****h3m1", "apiSecret": "********"}}).
 *
 * @param connected        a broker session (daily access token) is live
 * @param sessionExpiresAt when that session ends, or null when not connected
 */
public record BrokerAccountView(String brokerCode, String displayName, Map<String, String> maskedFields,
		boolean connected, Instant sessionExpiresAt, Instant updatedAt) {
}
