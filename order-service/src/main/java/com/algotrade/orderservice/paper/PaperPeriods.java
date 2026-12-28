package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradePlanRepository;

/**
 * The runs of a trader's paper account. A reset ends the current period, freezing its results
 * (trades, wins, profit before and after charges, the cash it ended with), and starts the next with
 * the new money; nothing of the old one is lost. A period's trades are the paper plans closed in it:
 * a reset needs every plan closed, so no trade spans two periods. On paper, in a transaction.
 */
@Component
public class PaperPeriods {

	/**
	 * A period and its results; the current one's are as of now.
	 *
	 * @param cash    the cash it ended with (the current one: the cash now)
	 * @param charges null when a trade's charges were not recorded (then netPnl too)
	 */
	public record PeriodView(int number, BigDecimal startingCapital, Instant startedAt, Instant endedAt,
			boolean current, BigDecimal cash, int trades, int wins, BigDecimal grossPnl, BigDecimal charges,
			BigDecimal netPnl) {}

	private record Stats(int trades, int wins, BigDecimal gross, BigDecimal charges) {}

	private final PaperPeriodRepository periods;
	private final TradePlanRepository plans;
	private final Clock clock;

	public PaperPeriods(PaperPeriodRepository periods, TradePlanRepository plans, Clock clock) {
		this.periods = periods;
		this.plans = plans;
		this.clock = clock;
	}

	/** Ends the current period with the account as it is, and starts the next with {@code capital}. */
	public void reset(PaperAccount account, BigDecimal capital) {
		Instant now = clock.instant();
		PaperPeriod current = current(account);
		Stats s = stats(account.getUserId(), current.getStartedAt(), now);
		current.end(now, account.getCash(), s.trades(), s.wins(), s.gross(), s.charges());
		periods.saveAndFlush(current); // ended before the next one starts (one current period per trader)
		periods.save(PaperPeriod.start(account.getUserId(), current.getNumber() + 1, capital, now));
	}

	/** Every period, newest first. */
	public List<PeriodView> list(PaperAccount account) {
		current(account);
		Instant now = clock.instant();
		List<PeriodView> views = new ArrayList<>();
		for (PaperPeriod p : periods.findByUserIdOrderByNumberDesc(account.getUserId())) {
			if (p.getEndedAt() == null) {
				Stats s = stats(account.getUserId(), p.getStartedAt(), now);
				views.add(new PeriodView(p.getNumber(), p.getStartingCapital(), p.getStartedAt(), null, true,
						account.getCash(), s.trades(), s.wins(), s.gross(), s.charges(),
						s.charges() == null ? null : s.gross().subtract(s.charges())));
			} else {
				views.add(new PeriodView(p.getNumber(), p.getStartingCapital(), p.getStartedAt(), p.getEndedAt(), false,
						p.getEndingCash(), p.getTrades(), p.getWins(), p.getGrossPnl(), p.getCharges(), p.getNetPnl()));
			}
		}
		return views;
	}

	/** The current period; the first is made on first need, from when the account was made. */
	private PaperPeriod current(PaperAccount account) {
		long userId = account.getUserId();
		return periods.findByUserIdAndEndedAtIsNull(userId).orElseGet(() -> {
			List<PaperPeriod> all = periods.findByUserIdOrderByNumberDesc(userId);
			PaperPeriod next = all.isEmpty()
					? PaperPeriod.start(userId, 1, account.getStartingCapital(), account.getCreatedAt())
					: PaperPeriod.start(userId, all.getFirst().getNumber() + 1, account.getStartingCapital(),
							all.getFirst().getEndedAt());
			return periods.saveAndFlush(next);
		});
	}

	private Stats stats(long userId, Instant from, Instant to) {
		List<TradePlan> closed = plans.findByUserIdAndStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(
				userId, PlanStatus.CLOSED, from, to.plusNanos(1));
		int wins = 0;
		BigDecimal gross = BigDecimal.ZERO.setScale(2);
		BigDecimal charges = BigDecimal.ZERO.setScale(2);
		for (TradePlan p : closed) {
			BigDecimal pnl = p.getRealizedPnl() == null ? BigDecimal.ZERO : p.getRealizedPnl();
			gross = gross.add(pnl);
			wins += pnl.signum() > 0 ? 1 : 0;
			charges = charges == null || p.getCharges() == null ? null : charges.add(p.getCharges());
		}
		return new Stats(closed.size(), wins, gross, charges);
	}
}
