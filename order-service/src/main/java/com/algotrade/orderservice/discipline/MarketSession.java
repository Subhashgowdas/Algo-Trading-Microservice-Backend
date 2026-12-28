package com.algotrade.orderservice.discipline;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Whether an instrument's exchange trades now.
 *
 * @param open     it takes orders now
 * @param changeAt when it closes (open) or opens next (closed)
 * @param practice a simulated broker: it fills at the last price while the market is closed too
 */
public record MarketSession(boolean open, Instant changeAt, boolean practice) {

	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(IST);
	private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH).withZone(IST);

	/** "15:40" while open, "Mon 28 Dec, 09:15" while closed. */
	String until() {
		return (open ? TIME : DAY_TIME).format(changeAt);
	}
}
