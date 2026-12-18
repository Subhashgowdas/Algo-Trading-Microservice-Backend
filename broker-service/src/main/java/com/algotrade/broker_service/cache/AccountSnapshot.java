package com.algotrade.broker_service.cache;

import java.time.Instant;

import com.algotrade.broker_service.entity.BrokerAccount;

/**
 * A {@code broker_accounts} row as kept in Redis (L2): secrets stay encrypted, exactly as in the
 * database. {@code absent} marks "this user has no account at this broker" (never had one, or row
 * {@code id} was deleted).
 * <p>
 * Order: a copy replaces another only if it is newer, by (row id, then version), where an absent
 * marker ranks above every version of its row. So a slow reader can never write back a state that
 * a later change or a deletion has replaced, and a new row (higher id) always wins.
 */
public record AccountSnapshot(long id, long userId, String brokerCode, boolean absent, String encryptedCredentials,
		String encryptedAccessToken, Instant accessTokenExpiresAt, Instant lastConnectedAt,
		Instant lastSessionExpiresAt, Instant updatedAt, long version) {

	public static AccountSnapshot of(BrokerAccount account) {
		return new AccountSnapshot(account.getId() == null ? 0 : account.getId(), account.getUserId(),
				account.getBrokerCode(), false, account.getEncryptedCredentials(), account.getEncryptedAccessToken(),
				account.getAccessTokenExpiresAt(), account.getLastConnectedAt(), account.getLastSessionExpiresAt(),
				account.getUpdatedAt(), account.getVersion());
	}

	/** @param rowId the deleted row's id, or 0 when the user never had an account at this broker */
	public static AccountSnapshot absent(long userId, String brokerCode, long rowId) {
		return new AccountSnapshot(rowId, userId, brokerCode, true, null, null, null, null, null, null, 0);
	}

	/** Version rank: an absent marker outranks every version of its row. */
	public long rank() {
		return absent ? Long.MAX_VALUE : version;
	}

	public boolean isNewerThan(AccountSnapshot other) {
		return id != other.id ? id > other.id : rank() > other.rank();
	}

	/** The user has had a broker session on this account before (for "reconnect" vs "first setup"). */
	public boolean connectedBefore() {
		return lastConnectedAt != null || lastSessionExpiresAt != null || accessTokenExpiresAt != null;
	}

	/** When the current session ends, or when the last one ended; null if there never was one. */
	public Instant sessionExpiresAt() {
		return accessTokenExpiresAt != null ? accessTokenExpiresAt : lastSessionExpiresAt;
	}

	@Override
	public String toString() {
		return "AccountSnapshot[id=" + id + ", userId=" + userId + ", brokerCode=" + brokerCode + ", absent=" + absent
				+ ", version=" + version + ", accessTokenExpiresAt=" + accessTokenExpiresAt + ", secrets=<redacted>]";
	}
}
