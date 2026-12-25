package com.algotrade.orderservice.reports;

import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.charges.Charged;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.reports.TradeResults.Results;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradePlanRepository;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/**
 * Audits of the bound side, worked out when asked from the plans and charges as they are. A single day is
 * compared with the last day before it that had a trade (not an empty weekend); a longer period with the
 * same number of days just before it.
 */
@Service
@Transactional(readOnly = true)
public class TradeAudits {

	private final TradeResults results;
	private final TradePlanRepository plans;
	private final Clock clock;

	TradeAudits(TradeResults results, TradePlanRepository plans, Clock clock) {
		this.results = results;
		this.plans = plans;
		this.clock = clock;
	}

	/** One trader's; with nothing traded, an audit of zeros. No days given: today. */
	public TradeAudit of(long userId, LocalDate from, LocalDate to) {
		LocalDate end = to != null ? to : from != null ? from : LocalDate.now(clock);
		LocalDate start = from != null ? from : end;
		check(start, end);
		Results all = results.read(start, end);
		return audit(userId, start, end, byUser(all).getOrDefault(userId, new Results(List.of(), List.of())));
	}

	/** Everyone who closed a trade or was charged in these days. */
	public List<TradeAudit> all(LocalDate from, LocalDate to) {
		check(from, to);
		return byUser(results.read(from, to)).entrySet().stream()
				.map(e -> audit(e.getKey(), from, to, e.getValue())).toList();
	}

	private TradeAudit audit(long userId, LocalDate from, LocalDate to, Results now) {
		long days = ChronoUnit.DAYS.between(from, to) + 1;
		LocalDate beforeTo = days > 1 ? from.minusDays(1) : lastTradedBefore(userId, from).orElse(null);
		LocalDate beforeFrom = beforeTo == null ? null : beforeTo.minusDays(days - 1);
		Results before = beforeTo == null ? null : byUser(results.read(beforeFrom, beforeTo)).get(userId);
		int refused = plans.countByUserIdAndStatusAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(userId,
				PlanStatus.REJECTED, results.startOf(from), results.startOf(to.plusDays(1)));
		return TradeAudit.of(userId, ModeContext.require(), from, to, now, refused, beforeFrom, beforeTo, before);
	}

	private Optional<LocalDate> lastTradedBefore(long userId, LocalDate day) {
		return plans.findFirstByUserIdAndStatusAndClosedAtLessThanOrderByClosedAtDesc(userId, PlanStatus.CLOSED,
				results.startOf(day)).map(TradePlan::getClosedAt).map(results::dayOf);
	}

	private static Map<Long, Results> byUser(Results all) {
		return all.by(TradePlan::getUserId, Charged::getUserId);
	}

	private static void check(LocalDate from, LocalDate to) {
		if (from.isAfter(to) || ChronoUnit.DAYS.between(from, to) >= SnapshotController.MAX_DAYS) {
			throw new TradingException(TradingError.INVALID_RANGE, "from is on or before to, at most "
					+ SnapshotController.MAX_DAYS + " days.");
		}
	}
}
