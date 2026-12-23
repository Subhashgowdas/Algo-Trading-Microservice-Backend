package com.algotrade.orderservice.settings;

/**
 * Where the value binding a trader comes from. On live, a lock beats everything: the trader's own
 * lock, then their role's; then the trader's own value; then the role's default.
 */
public enum Source {
	USER, ROLE,
	/** An admin locked this setting for the trader (live only). */
	USER_LOCK,
	/** An admin locked this setting for everyone holding the role (live only). */
	ROLE_LOCK
}
