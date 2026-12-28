package com.algotrade.authservice.exception;

/** The step between password and two-factor code is unknown, used or expired: sign in again. */
public class ChallengeExpiredException extends RuntimeException {

	public ChallengeExpiredException() {
		super("Your sign-in took too long. Sign in again.");
	}
}
