package com.algotrade.email.template;

/** What kind of email a template is; it decides whether its reader may turn it off. */
public enum EmailCategory {

	/** Codes and notices about the account: always sent. */
	SECURITY,
	/** Daily and weekly reports. */
	REPORT,
	/** Something happened to a position or an order. */
	ALERT,
	REMINDER;

	/** Whether a user may switch emails of this kind off, or unsubscribe from them. */
	public boolean optional() {
		return this != SECURITY;
	}
}
