package com.algotrade.notification.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Work done round after round. A round that fails (another service or the database is away) is simply
 * done again next time; the log says when it starts to fail and when it works again, not every time.
 */
public final class RepeatedJob {

	private static final Logger log = LoggerFactory.getLogger(RepeatedJob.class);

	private final String name;
	private boolean failing;

	public RepeatedJob(String name) {
		this.name = name;
	}

	public synchronized void round(Runnable work) {
		try {
			work.run();
			if (failing) {
				log.info("{}: works again", name);
			}
			failing = false;
		} catch (RuntimeException e) {
			if (!failing) {
				log.warn("{}: failed, tried again every round", name, e);
			}
			failing = true;
		}
	}
}
