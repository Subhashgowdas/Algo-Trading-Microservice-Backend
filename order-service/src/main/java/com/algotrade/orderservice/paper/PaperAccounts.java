package com.algotrade.orderservice.paper;

import java.time.Clock;

import org.springframework.stereotype.Component;

/**
 * The user's paper account, locked until the transaction ends. Its row is also the user's lock:
 * every change to a user's plans and orders takes it first, so they happen one at a time (two
 * submits cannot both use the last entry of the day), while different users never wait for each
 * other.
 */
@Component
public class PaperAccounts {

	private final PaperAccountRepository accounts;
	private final PaperProperties paper;
	private final Clock clock;

	public PaperAccounts(PaperAccountRepository accounts, PaperProperties paper, Clock clock) {
		this.accounts = accounts;
		this.paper = paper;
		this.clock = clock;
	}

	/** Must run inside a transaction. Creates the account on first use. */
	public PaperAccount locked(long userId) {
		accounts.createIfAbsent(userId, paper.startingCapital(), clock.instant());
		return accounts.lock(userId).orElseThrow();
	}
}
