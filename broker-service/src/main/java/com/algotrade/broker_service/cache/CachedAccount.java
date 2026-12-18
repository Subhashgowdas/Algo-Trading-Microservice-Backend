package com.algotrade.broker_service.cache;

import java.util.Map;

import com.algotrade.broker_service.model.BrokerCredentials;

/**
 * An in-memory (L1) entry: the stored row plus its decrypted form, so the trading hot path does no
 * decryption. Never logged: {@link #toString()} leaves the secrets out.
 *
 * @param snapshot    the row; {@code snapshot.absent()} means "no account"
 * @param fields      decrypted credential form values; null when absent
 * @param credentials what broker adapters get; null when absent
 */
public record CachedAccount(AccountSnapshot snapshot, Map<String, String> fields, BrokerCredentials credentials) {

	public CachedAccount {
		fields = fields == null ? null : Map.copyOf(fields);
	}

	public static CachedAccount absent(AccountSnapshot snapshot) {
		return new CachedAccount(snapshot, null, null);
	}

	public boolean isAbsent() {
		return snapshot.absent();
	}

	@Override
	public String toString() {
		return "CachedAccount[" + snapshot + "]";
	}
}
