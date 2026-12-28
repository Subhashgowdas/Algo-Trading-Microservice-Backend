package com.algotrade.marketdata;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** A clock in IST that a test moves. */
public final class TestClock extends Clock {

	public static final ZoneId IST = ZoneId.of("Asia/Kolkata");

	private volatile Instant now;

	public TestClock(String localIst) {
		this.now = ist(localIst);
	}

	public static Instant ist(String local) {
		return LocalDateTime.parse(local).atZone(IST).toInstant();
	}

	public void set(String localIst) {
		now = ist(localIst);
	}

	public void advance(Duration d) {
		now = now.plus(d);
	}

	@Override
	public ZoneId getZone() {
		return IST;
	}

	@Override
	public Clock withZone(ZoneId zone) {
		return this;
	}

	@Override
	public Instant instant() {
		return now;
	}
}
