package com.algotrade.orderservice.reports;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.orderservice.trading.OrderManager;

/**
 * Keeps what every trader's account is worth, day by day, on each side: read on weekdays after the share
 * market closes and again after the commodity market does; the day's last reading stays. An account that
 * cannot be valued then (no login at the broker, no price) has no value for that reading.
 */
@Component
public class AccountValues {

	private static final Logger log = LoggerFactory.getLogger(AccountValues.class);

	private final BrokerSides sides;
	private final OrderManager manager;
	private final AccountValuer valuer;
	private final AccountValueRepository values;
	private final TransactionTemplate transactions;
	private final Clock clock;

	AccountValues(BrokerSides sides, OrderManager manager, AccountValuer valuer, AccountValueRepository values,
			PlatformTransactionManager transactionManager, Clock clock) {
		this.sides = sides;
		this.manager = manager;
		this.valuer = valuer;
		this.values = values;
		this.transactions = new TransactionTemplate(transactionManager);
		this.clock = clock;
	}

	@Scheduled(cron = "${app.reports.account-value-cron:0 40 15,23 * * MON-FRI}", zone = "${app.trading.zone:Asia/Kolkata}")
	public void tick() {
		for (TradingMode mode : TradingMode.values()) {
			ModeContext.run(mode, () -> {
				for (long userId : manager.traders()) {
					sides.codes().forEach(broker -> keep(userId, broker));
				}
			});
		}
	}

	/** Reads the account now and keeps it as today's; the broker is asked before the transaction opens. */
	private void keep(long userId, String broker) {
		try {
			valuer.value(userId, broker).ifPresentOrElse(value -> transactions.executeWithoutResult(status -> {
				Instant now = clock.instant();
				LocalDate day = LocalDate.now(clock);
				AccountValue row = values.findByUserIdAndBrokerCodeAndDay(userId, broker, day)
						.orElseGet(() -> new AccountValue(userId, broker, day));
				row.read(value, now);
				values.save(row);
			}), () -> log.info("The {} account of user {} has no value now: a price is missing", broker, userId));
		} catch (BrokerDataException e) {
			log.info("The {} account of user {} has no value now: {}", broker, userId, e.getMessage());
		} catch (RuntimeException e) {
			log.warn("The {} account of user {} could not be valued", broker, userId, e);
		}
	}
}
