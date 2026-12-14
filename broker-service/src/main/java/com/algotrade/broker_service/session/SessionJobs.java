package com.algotrade.broker_service.session;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.broker_service.cache.BrokerAccountCache;
import com.algotrade.broker_service.cache.RedisJobLock;
import com.algotrade.broker_service.service.CredentialService;

/** Scheduled housekeeping for broker sessions and the account cache. */
@Component
public class SessionJobs {

	private static final Logger log = LoggerFactory.getLogger(SessionJobs.class);

	private final CredentialService credentials;
	private final BrokerAccountCache accountCache;
	private final RedisJobLock lock;

	public SessionJobs(CredentialService credentials, BrokerAccountCache accountCache, RedisJobLock lock) {
		this.credentials = credentials;
		this.accountCache = accountCache;
		this.lock = lock;
	}

	/**
	 * After the brokers' morning reset (06:00 Zerodha, 06:30 Fyers): removes ended session tokens.
	 * A user's screens already show the session as expired at the exact time; this only cleans up.
	 */
	@Scheduled(cron = "${app.session.sweep-cron:0 15 6 * * *}", zone = "${app.trading.zone:Asia/Kolkata}")
	public void sweepExpiredSessions() {
		lock.runExclusively("session-sweep", Duration.ofMinutes(10), () -> {
			int cleared = credentials.sweepExpiredSessions();
			log.info("Session sweep: cleared {} ended broker sessions", cleared);
		});
	}

	/** Writes to Redis that failed while it was down, so it cannot keep an outdated copy. */
	@Scheduled(fixedDelay = 10_000, initialDelay = 10_000)
	public void retryFailedCacheWrites() {
		accountCache.retryFailedWrites();
	}
}
