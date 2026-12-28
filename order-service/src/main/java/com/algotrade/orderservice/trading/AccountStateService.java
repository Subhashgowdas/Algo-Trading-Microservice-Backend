package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.algotrade.orderservice.discipline.AccountState;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.HeldPosition;
import com.algotrade.orderservice.discipline.OptionUse;
import com.algotrade.orderservice.discipline.SectorUse;
import com.algotrade.orderservice.discipline.Side;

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
	 * @param on               what the plan trades, for the re-entry wait, the option rules and the sector limit
	 *                         ({@link PlanInstrument#NONE}: no plan)
	 */
	public AccountState stateOf(long userId, BigDecimal cash, String brokerCode, String lossBudgetBroker,
			PlanInstrument on) {
		Instant now = clock.instant();
		LocalDate today = LocalDate.ofInstant(now, clock.getZone());
		Instant dayStart = today.atStartOfDay(clock.getZone()).toInstant();
		Instant weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).atStartOfDay(clock.getZone())
				.toInstant();
		// A day more than the week: a loss late on Sunday still counts for Monday morning's pauses.
		List<TradePlan> recent = plans.recentAndActive(userId, weekStart.minus(Duration.ofDays(1)), ACTIVE);
		return of(recent, cash, dayStart, weekStart, brokerCode, lossBudgetBroker, on);
	}

	/** Pure: exposed for tests. {@code brokerCode} null: every broker's money counts. */
	static AccountState of(List<TradePlan> recent, BigDecimal cash, Instant dayStart, Instant weekStart,
			String brokerCode, String lossBudgetBroker, PlanInstrument on) {
		List<TradePlan> active = recent.stream().filter(p -> p.getStatus().isActive())
				.filter(p -> brokerCode == null || brokerCode.equals(p.getBrokerCode())).toList();
		List<TradePlan> closed = recent.stream()
				.filter(p -> p.getStatus() == PlanStatus.CLOSED && p.getClosedAt() != null)
				.sorted(Comparator.comparing(TradePlan::getClosedAt).reversed())
				.toList();

		BigDecimal blocked = sum(active.stream().map(TradePlan::getBlockedAmount).toList());
		BigDecimal openRisk = sum(active.stream().map(TradePlan::getRiskAmount).toList());
		int entriesToday = trades(recent.stream()
				.filter(p -> p.getStatus() != PlanStatus.REJECTED && !p.getCreatedAt().isBefore(dayStart)).toList()).size();
		List<TradePlan> closedToday = closed.stream().filter(p -> !p.getClosedAt().isBefore(dayStart)).toList();
		BigDecimal realizedToday = sum(closedToday.stream()
				.filter(p -> lossBudgetBroker == null || lossBudgetBroker.equals(p.getBrokerCode()))
				.map(TradePlan::getRealizedPnl).toList());
		BigDecimal realizedWeek = sum(closed.stream().filter(p -> !p.getClosedAt().isBefore(weekStart))
				.map(TradePlan::getRealizedPnl).toList());
		int streak = 0;
		for (List<TradePlan> trade : whole(closedToday, recent)) { // newest first
			if (result(trade).signum() >= 0) {
				break;
			}
			streak++;
		}
		Instant lastLoss = whole(closed, recent).stream().filter(trade -> result(trade).signum() < 0)
				.map(trade -> trade.getFirst().getClosedAt()).findFirst().orElse(null);
		Instant lastExit = on.name() == null ? null
				: closed.stream().filter(p -> on.name().equals(p.getInstrument())).map(TradePlan::getClosedAt)
						.findFirst().orElse(null);

		List<TradePlan> here = recent.stream()
				.filter(p -> brokerCode == null || brokerCode.equals(p.getBrokerCode())).toList();
		OptionUse options = new OptionUse(premiumSince(here, dayStart), cover(active, on.snapshot()));
		return new AccountState(cash.add(blocked), cash, positions(active), openRisk, entriesToday, realizedToday,
				realizedWeek, streak, lastLoss, lastExit, null, options, sector(active, on.sector()), held(active, on.name()));
	}

	/** How many positions the active plans make: several orders for one instrument and side are one, as a strategy is. */
	private static int positions(List<TradePlan> active) {
		return (int) active.stream().map(p -> p.isLeg() ? p.getStrategyId() : p.getInstrument() + "|" + p.getSide()).distinct()
				.count();
	}

	/** What the active plans hold in {@code instrument}, by side. A strategy's legs belong to it: they are not added to. */
	private static Map<Side, HeldPosition> held(List<TradePlan> active, String instrument) {
		Map<Side, HeldPosition> held = new EnumMap<>(Side.class);
		if (instrument != null) {
			active.stream().filter(p -> !p.isLeg() && instrument.equals(p.getInstrument()))
					.forEach(p -> held.merge(p.getSide(), new HeldPosition(p.getQuantity(), p.entryValue(), p.getBlockedAmount(),
							p.getRiskAmount()), HeldPosition::plus));
		}
		return held;
	}

	/** The plans by the trade they are: each one of its own, but the legs of a strategy together, as they are placed. */
	private static Collection<List<TradePlan>> trades(List<TradePlan> plans) {
		return plans.stream().collect(Collectors.groupingBy(p -> p.isLeg() ? p.getStrategyId() : p, LinkedHashMap::new,
				Collectors.toList())).values();
	}

	/** The trades that are over: a strategy counts once its last leg is closed. */
	private static List<List<TradePlan>> whole(List<TradePlan> closed, List<TradePlan> recent) {
		Set<Long> atWork = recent.stream().filter(p -> p.isLeg() && p.getStatus().isActive()).map(TradePlan::getStrategyId)
				.collect(Collectors.toSet());
		return trades(closed.stream().filter(p -> !p.isLeg() || !atWork.contains(p.getStrategyId())).toList()).stream().toList();
	}

	private static BigDecimal result(List<TradePlan> trade) {
		return sum(trade.stream().map(TradePlan::getRealizedPnl).toList());
	}

	/** What the open positions and waiting entries of {@code sector} set aside. */
	private static SectorUse sector(List<TradePlan> active, String sector) {
		return sector == null ? SectorUse.NONE : new SectorUse(sector, sum(active.stream()
				.filter(p -> sector.equals(p.sectorOrUnderlying())).map(TradePlan::getBlockedAmount).toList()));
	}

	/** Premium paid since {@code dayStart} for options bought: filled entries, and those still waiting. */
	private static BigDecimal premiumSince(List<TradePlan> plans, Instant dayStart) {
		return sum(plans.stream()
				.filter(p -> p.getSide() == Side.LONG && p.snapshot().filter(InstrumentSnapshot::isOption).isPresent())
				.filter(p -> p.getStatus().isActive() || p.getEntryFilledAt() != null)
				.filter(p -> !(p.getEntryFilledAt() == null ? p.getCreatedAt() : p.getEntryFilledAt()).isBefore(dayStart))
				.map(p -> p.getEntryFillPrice() != null ? p.getEntryFillPrice().multiply(unitsOf(p))
						: p.isLeg() ? p.getEntryPrice().multiply(unitsOf(p)) // it sets aside a share of its strategy's margin
								: p.getBlockedAmount())
				.toList());
	}

	/**
	 * Units of options bought that cap the loss when {@code contract} is sold: the same underlying, call or put
	 * alike, expiring no earlier, open or being bought at market; less what the options sold already use. The legs
	 * of a strategy cover each other, not what is sold beside it: they are closed together. Null when
	 * {@code contract} is not an option.
	 */
	private static BigDecimal cover(List<TradePlan> active, InstrumentSnapshot contract) {
		if (contract == null || !contract.isOption()) {
			return null;
		}
		BigDecimal cover = BigDecimal.ZERO;
		for (TradePlan plan : active) {
			InstrumentSnapshot held = plan.snapshot().orElse(null);
			if (held == null || plan.isLeg() || contract.underlying() == null || !contract.underlying().equals(held.underlying())
					|| !contract.instrumentType().equals(held.instrumentType())) {
				continue;
			}
			boolean bought = plan.getStatus() == PlanStatus.OPEN || plan.getEntryType() == EntryType.MARKET;
			if (plan.getSide() == Side.SHORT) {
				cover = cover.subtract(unitsOf(plan));
			} else if (bought && !held.expiry().isBefore(contract.expiry())) {
				cover = cover.add(unitsOf(plan));
			}
		}
		return cover.max(BigDecimal.ZERO);
	}

	private static BigDecimal unitsOf(TradePlan plan) {
		return BigDecimal.valueOf(plan.getQuantity()).multiply(plan.units());
	}

	private static BigDecimal sum(List<BigDecimal> amounts) {
		return amounts.stream().filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
	}
}
