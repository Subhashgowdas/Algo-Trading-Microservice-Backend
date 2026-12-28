package com.algotrade.orderservice.trading;

/**
 * Why a position closed: its stop or target filled, the trader exited by hand, it was closed at
 * once because its stop could not be placed (NO_STOP: a position never stays unprotected), it
 * was an intraday (MIS) position closed by AlgoTrade before the broker's square-off (SQUARE_OFF), or
 * a future or option settled by the exchange at its expiry (EXPIRED: no order, the settlement price). A leg closed
 * because its strategy could not be opened whole is UNWOUND.
 */
public enum ExitReason {
	STOP, TARGET, MANUAL, NO_STOP, SQUARE_OFF, EXPIRED, UNWOUND
}
