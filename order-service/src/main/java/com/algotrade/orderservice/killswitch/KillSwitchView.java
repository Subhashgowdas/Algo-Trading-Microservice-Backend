package com.algotrade.orderservice.killswitch;

import java.time.Instant;
import java.util.List;

/**
 * A kill switch as the screen shows it: one scope's own switch, and what else stops it.
 *
 * @param scope       ALL (stop everything), PAPER, or a live broker's code (ZERODHA)
 * @param on          this scope's own switch is stopping new entries now
 * @param releaseAt   when a requested release takes effect (null: none requested)
 * @param platformOn  the platform switch (set by an admin) is on, whatever this one says
 * @param allOn       the user's "stop everything" switch is on (for an account's view: it stops this
 *                    account too)
 * @param engaged     every scope of the user's that is on now
 */
public record KillSwitchView(String scope, boolean on, String reason, Instant engagedAt, Instant releaseAt,
		boolean platformOn, String platformReason, boolean allOn, List<String> engaged) {}
