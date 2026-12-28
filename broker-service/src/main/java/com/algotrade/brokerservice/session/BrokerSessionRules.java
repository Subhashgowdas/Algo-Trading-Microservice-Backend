package com.algotrade.brokerservice.session;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import com.algotrade.brokerservice.broker.BrokerLogin;

/**
 * When a stored session ends: the earlier of the broker's own rule ({@link BrokerLogin#sessionEndsAt})
 * and what the broker said at login, and never more than {@link BrokerLogin#MAX_SESSION} away. So
 * neither a lenient answer nor a rule change at the broker can make us trust a dead token.
 */
public final class BrokerSessionRules {

	private BrokerSessionRules() {}

	/**
	 * @param issuedAt when the token was issued (now)
	 * @param reported what the broker said at login; null if it did not say
	 */
	public static Instant expiresAt(BrokerLogin login, Instant issuedAt, Instant reported) {
		Instant rule = earlier(login.sessionEndsAt(issuedAt), issuedAt.plus(BrokerLogin.MAX_SESSION));
		if (!rule.isAfter(issuedAt)) {
			rule = issuedAt.plus(BrokerLogin.MAX_SESSION);
		}
		return reported == null || !reported.isAfter(issuedAt) ? rule : earlier(reported, rule);
	}

	/** The next time the clock in {@code zone} shows {@code time}, strictly after {@code from}. */
	public static Instant next(Instant from, LocalTime time, ZoneId zone) {
		ZonedDateTime local = from.atZone(zone);
		ZonedDateTime candidate = local.toLocalDate().atTime(time).atZone(zone);
		return (candidate.isAfter(local) ? candidate : candidate.plusDays(1)).toInstant();
	}

	private static Instant earlier(Instant a, Instant b) {
		return a.isBefore(b) ? a : b;
	}
}
