package com.algotrade.orderservice.trading;

/** ENTRY opens the position; STOP and TARGET protect it (one cancels the other); EXIT closes it by hand. */
public enum OrderRole {
	ENTRY, STOP, TARGET, EXIT
}
