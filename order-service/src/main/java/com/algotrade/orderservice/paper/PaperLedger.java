package com.algotrade.orderservice.paper;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.trading.PlanMoney;

/**
 * Paper's cash, moved as its plans move money: in the same transaction as the plan (a listener runs
 * on the publishing thread), so a plan and its cash never disagree. Plans at a live broker are not
 * paper's: the broker keeps that money.
 */
@Component
public class PaperLedger {

	private final PaperAccounts accounts;

	public PaperLedger(PaperAccounts accounts) {
		this.accounts = accounts;
	}

	@EventListener
	public void on(PlanMoney money) {
		if (TradingMode.of(money.plan().getBrokerCode()) != TradingMode.PAPER) {
			return;
		}
		PaperAccount account = accounts.locked(money.plan().getUserId());
		switch (money) {
			case PlanMoney.Blocked b -> account.block(b.amount(), b.at());
			case PlanMoney.Released r -> account.release(r.blocked(), r.pnl(), r.at());
			case PlanMoney.Charged c -> account.charge(c.amount(), c.at());
		}
	}
}
