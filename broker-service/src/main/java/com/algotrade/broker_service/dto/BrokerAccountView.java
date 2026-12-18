package com.algotrade.broker_service.dto;

import java.time.Instant;
import java.util.Map;

import com.algotrade.broker_service.session.SessionState;

/**
 * A user's broker account as the client may see it: no secrets, only masked hints
 * (e.g. {@code {"apiKey": "****h3m1", "apiSecret": "********"}}).
 *
 * @param connected        a broker session (daily access token) is live: {@code sessionState} is
 *                         LIVE or EXPIRING_SOON
 * @param sessionState     NOT_CONNECTED (never logged in), EXPIRED, EXPIRING_SOON or LIVE
 * @param sessionExpiresAt when the live session ends, or when the last one ended; null if never connected
 * @param lastConnectedAt  when the user last completed a broker login; null if never (or before this was recorded)
 */
public record BrokerAccountView(String brokerCode, String displayName, Map<String, String> maskedFields,
		boolean connected, SessionState sessionState, Instant sessionExpiresAt, Instant lastConnectedAt,
		Instant updatedAt) {
}
