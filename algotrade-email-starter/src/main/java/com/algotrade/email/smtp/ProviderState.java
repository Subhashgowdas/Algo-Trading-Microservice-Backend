package com.algotrade.email.smtp;

import java.time.Duration;
import java.time.Instant;

/**
 * What is known about one provider: whether its login works, whether it is paused after repeated
 * failures, and the last error. Read by the sender to choose providers and by the health page.
 * Updated from several sender threads; each field is independent, so volatile is enough.
 */
public final class ProviderState {

	public enum Status {
		/** Not checked yet: used, since nothing says it is broken. */
		UNKNOWN,
		UP,
		/** Last check or send could not reach it; still tried, it may be back. */
		UNREACHABLE,
		/** Skipped until {@link #pausedUntil()}: repeated failures or a quota error. */
		PAUSED,
		/** Skipped until a login check passes: wrong username or password. */
		LOGIN_REJECTED
	}

	private final EmailProvider provider;
	private volatile boolean loginRejected;
	private volatile boolean reachable = true;
	private volatile boolean checked;
	private volatile Instant pausedUntil = Instant.EPOCH;
	private volatile int consecutiveFailures;
	private volatile String lastError;
	private volatile Instant lastSent;
	private volatile Instant lastChecked;

	public ProviderState(EmailProvider provider) {
		this.provider = provider;
	}

	public EmailProvider provider() {
		return provider;
	}

	public String name() {
		return provider.name();
	}

	public boolean isAvailable(Instant now) {
		return !loginRejected && !now.isBefore(pausedUntil);
	}

	public Status status(Instant now) {
		if (loginRejected) {
			return Status.LOGIN_REJECTED;
		}
		if (now.isBefore(pausedUntil)) {
			return Status.PAUSED;
		}
		if (!reachable) {
			return Status.UNREACHABLE;
		}
		return checked || lastSent != null ? Status.UP : Status.UNKNOWN;
	}

	synchronized void sent(Instant now) {
		consecutiveFailures = 0;
		reachable = true;
		lastSent = now;
	}

	/** A temporary failure; after {@code threshold} in a row the provider is paused. */
	synchronized void failed(Instant now, String error, int threshold, Duration pause) {
		lastError = error;
		reachable = false;
		if (++consecutiveFailures >= threshold) {
			pausedUntil = now.plus(pause);
			consecutiveFailures = 0;
		}
	}

	synchronized void pause(Instant now, String error, Duration pause) {
		lastError = error;
		pausedUntil = now.plus(pause);
	}

	synchronized void loginRejected(String error) {
		lastError = error;
		loginRejected = true;
	}

	/** Result of a login check: a passing check clears a rejected login and a pause. */
	synchronized void checked(Instant now, SmtpFailure failure) {
		checked = true;
		lastChecked = now;
		if (failure == null) {
			loginRejected = false;
			reachable = true;
			pausedUntil = Instant.EPOCH;
			consecutiveFailures = 0;
			return;
		}
		lastError = failure.detail();
		if (failure.kind() == SmtpFailure.Kind.LOGIN_REJECTED) {
			loginRejected = true;
		} else {
			reachable = false;
		}
	}

	public Instant pausedUntil() {
		return pausedUntil;
	}

	public String lastError() {
		return lastError;
	}

	public Instant lastSent() {
		return lastSent;
	}

	public Instant lastChecked() {
		return lastChecked;
	}
}
