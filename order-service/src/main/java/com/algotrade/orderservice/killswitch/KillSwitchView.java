package com.algotrade.orderservice.killswitch;

import java.time.Instant;

/**
 * A kill switch as the screen shows it.
 *
 * @param on          stopping new entries now
 * @param releaseAt   when a requested release takes effect (null: none requested)
 * @param platformOn  the platform switch (set by an admin) is on, whatever this one says
 */
public record KillSwitchView(boolean on, String reason, Instant engagedAt, Instant releaseAt, boolean platformOn,
		String platformReason) {}
