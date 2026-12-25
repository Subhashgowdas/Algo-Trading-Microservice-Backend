package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccountRepository;
import com.algotrade.orderservice.reports.TradeResults.Results;

/**
 * Writes each finished day's results, per trader and account, on each side (paper and live apart):
 * every hour at :05 it looks at the last {@link #DAYS} days (IST) and writes the snapshots not yet
 * written, so a day missed while the service was down is written when it is back. A snapshot is
 * written once and never changed. What counts as a day's is {@link TradeResults}'s to say. The paper cash
 * at the day's end is kept only when written before the next day's market opens (09:00 IST).
 */
@Component
public class DailySnapshots {

	static final int DAYS = 7;
	static final LocalTime CASH_UNTIL = LocalTime.of(9, 0);
	private static final Logger log = LoggerFactory.getLogger(DailySnapshots.class);

	private final TradeResults results;
	private final DailySnapshotRepository snapshots;
	private final PaperAccountRepository paperAccounts;
	private final TransactionTemplate transactions;
	private final ZoneId zone;
	private final Clock clock;

	DailySnapshots(TradeResults results, DailySnapshotRepository snapshots, PaperAccountRepository paperAccounts,
			PlatformTransactionManager transactionManager, TradingProperties trading, Clock clock) {
		this.results = results;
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
		Integer written = ModeContext.call(mode, () -> transactions.execute(status -> {
			record Account(long userId, String broker) {}
			Map<Account, Results> accounts = results.read(day, day).by(p -> new Account(p.getUserId(), p.getBrokerCode()),
					c -> new Account(c.getUserId(), c.getBrokerCode()));
			int count = 0;
			for (var e : accounts.entrySet()) {
				Account account = e.getKey();
				if (snapshots.existsByUserIdAndBrokerCodeAndDay(account.userId(), account.broker(), day)) {
					continue;
				}
				BigDecimal cash = withCash && mode == TradingMode.PAPER
						? paperAccounts.findById(account.userId()).map(PaperAccount::getCash).orElse(null) : null;
				snapshots.save(DailySnapshot.of(account.userId(), account.broker(), day, e.getValue().totals(), cash,
						clock.instant()));
				count++;
			}
			return count;
		}));
		return written == null ? 0 : written;
	}
}
