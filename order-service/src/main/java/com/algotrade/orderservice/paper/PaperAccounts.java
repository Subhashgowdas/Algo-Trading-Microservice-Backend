package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Clock;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * The user's paper account (paper.paper_accounts), locked until the transaction ends. Paper only:
 * with live bound it is refused, so a live decision can never lean on paper money. (The user's lock
 * for each side is {@code AccountLocks}, taken before this.)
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

	/** The trader's paper slippage in percent (0 with no account yet). On paper. */
	public BigDecimal slippagePercent(long userId) {
		if (ModeContext.current().orElse(null) != TradingMode.PAPER) {
			throw new IllegalStateException("The paper account is reached on paper only");
		}
		return accounts.findById(userId).map(PaperAccount::getSlippagePercent).orElse(BigDecimal.ZERO);
	}

	/** Must run inside a transaction, on paper. Creates the account on first use. */
	public PaperAccount locked(long userId) {
		if (ModeContext.current().orElse(null) != TradingMode.PAPER) {
			throw new IllegalStateException("The paper account is reached on paper only");
		}
		accounts.createIfAbsent(userId, paper.startingCapital(), clock.instant());
		return accounts.lock(userId).orElseThrow();
	}
}
