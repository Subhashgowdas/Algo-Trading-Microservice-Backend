package com.algotrade.authservice.entity;

/**
 * Why a refresh token stopped working. Only {@link #ROTATED} tokens take part in reuse
 * detection: presenting a token that was replaced by a newer one (after the grace window) means
 * two parties hold the session, so every session of the user is revoked. A token ended by the user
 * (logout, Sessions page) or by the system is simply rejected.
 */
public enum RevokeReason {
	/** Replaced by a newer token of the same session on refresh. */
	ROTATED,
	/** The browser logged out. */
	LOGOUT,
	/** Ended from the Sessions page. */
	SESSION_ENDED,
	/** "Sign out everywhere". */
	LOGOUT_ALL,
	/** The password was reset. */
	PASSWORD_RESET,
	/** A rotated token was reused: every session of the user was revoked. */
	REUSE_DETECTED,
	/** The account is no longer active (blocked or deleted). */
	USER_INACTIVE
}
