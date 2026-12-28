package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

/**
 * What is already in the plan's sector at its broker, for the sector exposure limit. The sector is the company's
 * (its futures and options too); a contract on an index is in that index's own.
 *
 * @param sector Financial Services, NIFTY; null when nothing says (then the limit cannot count it)
 * @param margin what the open positions and waiting entries of the sector set aside
 */
public record SectorUse(String sector, BigDecimal margin) {

	/** No sector known. */
	public static final SectorUse NONE = new SectorUse(null, BigDecimal.ZERO);
}
