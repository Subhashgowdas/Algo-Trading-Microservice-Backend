package com.algotrade.orderservice.trading;

/**
 * Why a position closed: its stop or target filled, the trader exited by hand, it was closed at
 * once because its stop could not be placed (NO_STOP: a position never stays unprotected), or it
 * was an intraday (MIS) position closed by AlgoTrade before the broker's square-off (SQUARE_OFF).
 */
public enum ExitReason {
	STOP, TARGET, MANUAL, NO_STOP, SQUARE_OFF
}
