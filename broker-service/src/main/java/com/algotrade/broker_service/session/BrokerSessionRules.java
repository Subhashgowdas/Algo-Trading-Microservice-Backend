package com.algotrade.broker_service.session;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * When a broker really ends a session, by the broker's published rules (checked 2026-12):
 * <ul>
 * <li>ZERODHA (Kite Connect): 06:00 IST the next morning.</li>
 * <li>UPSTOX: 03:30 IST the next morning.</li>
 * <li>FYERS: 06:30 IST the next morning (its refresh token needs the user's PIN, so no silent renew).</li>
 * <li>DHAN: 24 hours after the token was issued.</li>
 * <li>ANGELONE (SmartAPI): about a day; the token's own {@code exp} claim, reported by the adapter, wins.</li>
 * </ul>
 * The stored expiry is the earlier of this rule and what the adapter reported, so neither a lenient
 * adapter nor a broker change can make us trust a dead token. A broker without a rule gets at most 24 hours.
 */
public final class BrokerSessionRules {

	static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final Duration MAX = Duration.ofHours(24);

	private BrokerSessionRules() {}

	/**
	 * @param brokerCode       normalized broker code
	 * @param issuedAt         when the token was issued (now)
	 * @param adapterExpiresAt what the adapter reported; null if it did not say
	 */
	public static Instant expiresAt(String brokerCode, Instant issuedAt, Instant adapterExpiresAt) {
		Instant rule = ruleExpiry(brokerCode, issuedAt);
		if (adapterExpiresAt == null || !adapterExpiresAt.isAfter(issuedAt)) {
			return rule;
		}
		return adapterExpiresAt.isBefore(rule) ? adapterExpiresAt : rule;
	}

	static Instant ruleExpiry(String brokerCode, Instant issuedAt) {
		return switch (brokerCode) {
			case "ZERODHA" -> nextLocalTime(issuedAt, LocalTime.of(6, 0));
			case "UPSTOX" -> nextLocalTime(issuedAt, LocalTime.of(3, 30));
			case "FYERS" -> nextLocalTime(issuedAt, LocalTime.of(6, 30));
			default -> issuedAt.plus(MAX); // DHAN, ANGELONE and any broker without a fixed reset time
		};
	}

	/** The next time the IST clock shows {@code time}, strictly after {@code from}. */
	static Instant nextLocalTime(Instant from, LocalTime time) {
		ZonedDateTime local = from.atZone(IST);
		ZonedDateTime candidate = local.toLocalDate().atTime(time).atZone(IST);
		return (candidate.isAfter(local) ? candidate : candidate.plusDays(1)).toInstant();
	}
}
