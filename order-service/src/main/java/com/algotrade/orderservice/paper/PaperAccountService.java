package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.paper.PaperPriceBook.PaperPrice;
import com.algotrade.orderservice.trading.AccountLocks;
import com.algotrade.orderservice.trading.Instruments;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlanRepository;
import com.algotrade.orderservice.trading.TradingDtos.AccountView;
import com.algotrade.orderservice.trading.TradingDtos.PriceItem;
import com.algotrade.orderservice.trading.TradingDtos.SlippageView;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/**
 * The paper account's controls: its starting money and periods, its slippage, and the trader's
 * paper prices (live from the feed; typed ones only as a fallback).
 */
@Service
public class PaperAccountService {

	private final AccountLocks locks;
	private final PaperAccounts accounts;
	private final TradePlanRepository plans;
	private final PaperPeriods periods;
	private final PaperPrices prices;
	private final PaperExchange paper;
	private final Clock clock;

	public PaperAccountService(AccountLocks locks, PaperAccounts accounts, TradePlanRepository plans,
			PaperPeriods periods, PaperPrices prices, PaperExchange paper, Clock clock) {
		this.locks = locks;
		this.accounts = accounts;
		this.plans = plans;
		this.periods = periods;
		this.prices = prices;
		this.paper = paper;
		this.clock = clock;
	}

	/** Starts a new period with {@code startingCapital}; refused (409 POSITIONS_OPEN) while a plan is at work. */
	@Transactional
	public AccountView reset(long userId, BigDecimal startingCapital) {
		locks.lock(userId);
		PaperAccount account = accounts.locked(userId);
		if (!plans.findByUserIdAndStatusInOrderByIdDesc(userId, PlanStatus.ACTIVE).isEmpty()) {
			throw new TradingException(TradingError.POSITIONS_OPEN, "Close or cancel every open plan before resetting the account.");
		}
		periods.reset(account, startingCapital); // the old period and its trades are kept
		account.reset(startingCapital, clock.instant());
		return new AccountView(account.getStartingCapital(), account.getCash(), account.getCash());
	}

	/** Every run of the paper account, newest first, with its results (the current one's as of now). */
	@Transactional
	public List<PaperPeriods.PeriodView> periods(long userId) {
		locks.lock(userId);
		return periods.list(accounts.locked(userId));
	}

	/** The trader's paper slippage, in percent (0: off). */
	@Transactional
	public SlippageView slippage(long userId) {
		locks.lock(userId);
		return new SlippageView(accounts.locked(userId).getSlippagePercent());
	}

	/** Sets how much worse than the price paper market and stop orders fill (0 to 1%; 0: off). */
	@Transactional
	public SlippageView setSlippage(long userId, BigDecimal percent) {
		locks.lock(userId);
		PaperAccount account = accounts.locked(userId);
		account.slippage(percent, clock.instant());
		return new SlippageView(account.getSlippagePercent());
	}

	/** The trader's paper prices, each marked with where it came from (the live feed, or TYPED). */
	public List<PaperPrice> prices(long userId) {
		return prices.book().all(userId);
	}

	/**
	 * Typed prices, the fallback for when no live price comes (not logged in to the feed's broker):
	 * the trader's own paper orders they reach fill, and each fill is reported. An instrument the
	 * live feed priced in the last {@link PaperPrices#LIVE_FOR} is refused (409 LIVE_PRICE), so
	 * paper results stay honest; nothing is set then.
	 */
	public List<PaperPrice> updatePrices(long userId, List<PriceItem> items) {
		List<PriceItem> named = items.stream()
				.map(item -> new PriceItem(Instruments.normalize(item.instrument()), item.price())).toList();
		for (PriceItem item : named) {
			prices.liveNow(userId, item.instrument()).ifPresent(live -> {
				throw new TradingException(TradingError.LIVE_PRICE, item.instrument() + " has a live price from "
						+ BrokerProfile.name(live.source()) + " (" + live.lastPrice().toPlainString()
						+ "): typed prices are only for when no live price comes.");
			});
		}
		List<PaperPrice> updated = named.stream()
				.map(item -> prices.book().typed(userId, item.instrument(), item.price())).toList();
		for (PaperPrice price : updated) {
			paper.onPrice(userId, price.instrument(), price.lastPrice());
		}
		return updated;
	}
}
