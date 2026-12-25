package com.algotrade.orderservice.trading;

import java.time.Clock;
import java.util.List;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.mode.ModeContext;

/**
 * The user's lock on the bound side (paper or live), held until the transaction ends. Every change
 * to a user's plans and orders takes it first, so they happen one at a time (two submits cannot
 * both use the last entry of the day), while different users never wait for each other.
 * <p>
 * Each side has its own: a paper action never waits for a live one, nor the reverse. (Before SQL
 * 15 the paper account's row was this lock, for live trading too.)
 */
@Component
public class AccountLocks {

	private final AccountLockRepository locks;
	private final Clock clock;

	public AccountLocks(AccountLockRepository locks, Clock clock) {
		this.locks = locks;
		this.clock = clock;
	}

	/** Everyone who has ever traded on the bound side: each took this lock first. */
	public List<Long> traders() {
		ModeContext.require();
		return locks.userIds();
	}

	/** Must run inside a transaction, with a trading mode bound. */
	public void lock(long userId) {
		ModeContext.require();
		locks.createIfAbsent(userId, clock.instant());
		locks.lock(userId).orElseThrow();
	}
}
