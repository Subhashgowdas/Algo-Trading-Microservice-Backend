package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Service;

import com.algotrade.orderservice.discipline.AccountState;

/**
 * Builds the engine's {@link AccountState} from the user's active plans and the plans created or
 * closed this week (exchange time: the day starts at midnight, the week on Monday).
 * <p>
 * Money is per broker: capital, open positions and open risk count only the plan's broker, since
 * each broker holds its own funds. Behaviour is the trader's, at every broker: entries today, the
 * losing streak, the cooldown after a loss and the re-entry wait.
 */
@Service
public class AccountStateService {

	private static final EnumSet<PlanStatus> ACTIVE = EnumSet.of(PlanStatus.PENDING_ENTRY, PlanStatus.OPEN);

	private final TradePlanRepository plans;
	private final Clock clock;

	public AccountStateService(TradePlanRepository plans, Clock clock) {
		this.plans = plans;
		this.clock = clock;
	}

	/**
	 * @param cash             free money at the broker: the paper account's cash, or the live broker's funds
	 * @param brokerCode       whose capital and open positions count
	 * @param lossBudgetBroker null: today's losses at every broker count (one daily limit); else only this broker's
	 * @param instrument       the plan's instrument, for the re-entry wait (may be null)
	 */
	public AccountState stateOf(long userId, BigDecimal cash, String brokerCode, String lossBudgetBroker,
			String instrument) {
		Instant now = clock.instant();
		LocalDate today = LocalDate.ofInstant(now, clock.getZone());
		Instant dayStart = today.atStartOfDay(clock.getZone()).toInstant();
		Instant weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).atStartOfDay(clock.getZone())
				.toInstant();
		// A day more than the week: a loss late on Sunday still counts for Monday morning's pauses.
		List<TradePlan> recent = plans.recentAndActive(userId, weekStart.minus(Duration.ofDays(1)), ACTIVE);
		return of(recent, cash, dayStart, weekStart, brokerCode, lossBudgetBroker, instrument);
	}

	/** Pure: exposed for tests. {@code brokerCode} null: every broker's money counts. */
	static AccountState of(List<TradePlan> recent, BigDecimal cash, Instant dayStart, Instant weekStart,
			String brokerCode, String lossBudgetBroker, String instrument) {
		List<TradePlan> active = recent.stream().filter(p -> p.getStatus().isActive())
				.filter(p -> brokerCode == null || brokerCode.equals(p.getBrokerCode())).toList();
		List<TradePlan> closed = recent.stream()
				.filter(p -> p.getStatus() == PlanStatus.CLOSED && p.getClosedAt() != null)
				.sorted(Comparator.comparing(TradePlan::getClosedAt).reversed())
				.toList();

		BigDecimal blocked = sum(active.stream().map(TradePlan::getBlockedAmount).toList());
		BigDecimal openRisk = sum(active.stream().map(TradePlan::getRiskAmount).toList());
		int entriesToday = (int) recent.stream()
				.filter(p -> p.getStatus() != PlanStatus.REJECTED && !p.getCreatedAt().isBefore(dayStart))
				.count();
		List<TradePlan> closedToday = closed.stream().filter(p -> !p.getClosedAt().isBefore(dayStart)).toList();
		BigDecimal realizedToday = sum(closedToday.stream()
				.filter(p -> lossBudgetBroker == null || lossBudgetBroker.equals(p.getBrokerCode()))
				.map(TradePlan::getRealizedPnl).toList());
		BigDecimal realizedWeek = sum(closed.stream().filter(p -> !p.getClosedAt().isBefore(weekStart))
				.map(TradePlan::getRealizedPnl).toList());
		int streak = 0;
		for (TradePlan p : closedToday) { // newest first
			if (p.getRealizedPnl().signum() >= 0) {
				break;
			}
			streak++;
		}
		Instant lastLoss = closed.stream().filter(p -> p.getRealizedPnl().signum() < 0).map(TradePlan::getClosedAt)
				.findFirst().orElse(null);
		Instant lastExit = instrument == null ? null
				: closed.stream().filter(p -> instrument.equals(p.getInstrument())).map(TradePlan::getClosedAt)
						.findFirst().orElse(null);

		return new AccountState(cash.add(blocked), cash, active.size(), openRisk, entriesToday, realizedToday,
				realizedWeek, streak, lastLoss, lastExit);
	}

	private static BigDecimal sum(List<BigDecimal> amounts) {
		return amounts.stream().filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
	}
}
