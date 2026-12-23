package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.charges.ChargeAdjustment;
import com.algotrade.orderservice.charges.ChargeAdjustmentRepository;
import com.algotrade.orderservice.charges.FillCharge;
import com.algotrade.orderservice.charges.FillChargeRepository;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccountRepository;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradePlanRepository;

/**
 * Writes each finished day's results, per trader and account, on each side (paper and live apart):
 * every hour at :05 it looks at the last {@link #DAYS} days (IST) and writes the snapshots not yet
 * written, so a day missed while the service was down is written when it is back. A snapshot is
 * written once and never changed. A day is: positions closed that day (trades, wins, losses, gross
 * profit) and every fill made that day (fills, their charges, and the corrections made that day). The paper cash at the day's end is
 * kept only when written before the next day's market opens (09:00 IST).
 */
@Component
public class DailySnapshots {

	static final int DAYS = 7;
	static final LocalTime CASH_UNTIL = LocalTime.of(9, 0);
	private static final Logger log = LoggerFactory.getLogger(DailySnapshots.class);

	private final TradePlanRepository plans;
	private final FillChargeRepository fills;
	private final ChargeAdjustmentRepository adjustments;
	private final DailySnapshotRepository snapshots;
	private final PaperAccountRepository paperAccounts;
	private final TransactionTemplate transactions;
	private final ZoneId zone;
	private final Clock clock;

	public DailySnapshots(TradePlanRepository plans, FillChargeRepository fills, ChargeAdjustmentRepository adjustments,
			DailySnapshotRepository snapshots,
			PaperAccountRepository paperAccounts, PlatformTransactionManager transactionManager, TradingProperties trading,
			Clock clock) {
		this.plans = plans;
		this.fills = fills;
		this.adjustments = adjustments;
		this.snapshots = snapshots;
		this.paperAccounts = paperAccounts;
		this.transactions = new TransactionTemplate(transactionManager);
		this.zone = trading.zone();
		this.clock = clock;
	}

	@Scheduled(cron = "${app.reports.snapshot-cron:0 5 * * * *}", zone = "${app.trading.zone:Asia/Kolkata}")
	public void tick() {
		ZonedDateTime now = ZonedDateTime.now(clock.withZone(zone));
		for (int back = DAYS; back >= 1; back--) {
			LocalDate day = now.toLocalDate().minusDays(back);
			boolean withCash = back == 1 && now.toLocalTime().isBefore(CASH_UNTIL);
			for (TradingMode mode : TradingMode.values()) {
				try {
					write(mode, day, withCash);
				} catch (RuntimeException e) {
					log.warn("Daily {} snapshots of {} could not be written: {}", mode, day, e.toString());
				}
			}
		}
	}

	/** @return how many snapshots were written */
	public int write(TradingMode mode, LocalDate day, boolean withCash) {
		Instant from = day.atStartOfDay(zone).toInstant();
		Instant to = day.plusDays(1).atStartOfDay(zone).toInstant();
		Integer written = ModeContext.call(mode, () -> transactions.execute(status -> {
			record Key(long userId, String broker) {}
			final class Day {
				int trades, wins, losses, fills;
				BigDecimal gross = BigDecimal.ZERO.setScale(2);
				BigDecimal charges = BigDecimal.ZERO.setScale(2);
			}
			Map<Key, Day> days = new LinkedHashMap<>();
			List<TradePlan> closed = plans.findByStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(
					PlanStatus.CLOSED, from, to);
			for (TradePlan p : closed) {
				Day d = days.computeIfAbsent(new Key(p.getUserId(), p.getBrokerCode()), k -> new Day());
				BigDecimal pnl = p.getRealizedPnl() == null ? BigDecimal.ZERO : p.getRealizedPnl();
				d.trades++;
				d.wins += pnl.signum() > 0 ? 1 : 0;
				d.losses += pnl.signum() < 0 ? 1 : 0;
				d.gross = d.gross.add(pnl);
			}
			for (FillCharge c : fills.findByFilledAtGreaterThanEqualAndFilledAtLessThanOrderById(from, to)) {
				Day d = days.computeIfAbsent(new Key(c.getUserId(), c.getBrokerCode()), k -> new Day());
				d.fills++;
				d.charges = d.charges == null || c.getTotal() == null ? null : d.charges.add(c.getTotal());
			}
			for (ChargeAdjustment a : adjustments.findByAtGreaterThanEqualAndAtLessThanOrderById(from, to)) {
				Day d = days.computeIfAbsent(new Key(a.getUserId(), a.getBrokerCode()), k -> new Day());
				d.charges = d.charges == null || a.getTotal() == null ? null : d.charges.add(a.getTotal());
			}
			int count = 0;
			Instant now = clock.instant();
			for (var e : days.entrySet()) {
				Key k = e.getKey();
				if (snapshots.existsByUserIdAndBrokerCodeAndDay(k.userId(), k.broker(), day)) {
					continue;
				}
				Day d = e.getValue();
				BigDecimal cash = withCash && mode == TradingMode.PAPER
						? paperAccounts.findById(k.userId()).map(PaperAccount::getCash).orElse(null) : null;
				snapshots.save(DailySnapshot.of(k.userId(), k.broker(), day, d.trades, d.wins, d.losses, d.gross,
						d.charges, d.fills, cash, now));
				count++;
			}
			return count;
		}));
		return written == null ? 0 : written;
	}
}
