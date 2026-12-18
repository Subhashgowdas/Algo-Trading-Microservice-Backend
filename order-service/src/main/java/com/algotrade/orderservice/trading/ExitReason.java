package com.algotrade.orderservice.trading;

/**
 * Why a position closed: its stop or target filled, the trader exited by hand, or it was closed at
 * once because its stop could not be placed (NO_STOP: a position never stays unprotected).
 */
public enum ExitReason {
	STOP, TARGET, MANUAL, NO_STOP
}
