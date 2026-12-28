package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.charges.ChargeRate.Component;
import com.algotrade.orderservice.charges.ChargeRate.Side;

/** Rate rows for tests: the seeded Zerodha intraday and options rates (SQL 17), with ids. */
final class Rates {

	static final Instant FROM = Instant.parse("2026-12-22T18:30:00Z");
	private static long ids = 1000;

	private Rates() {}

	static ChargeRate rate(Segment segment, String exchange, Component component, Side side, String percent,
			String flat, String cap, boolean taxable, Instant from) {
		ChargeRate r = ChargeRate.of("ZERODHA", segment, exchange, component, side, new BigDecimal(percent),
				new BigDecimal(flat), cap == null ? null : new BigDecimal(cap), taxable, from, 0, null, from);
		ReflectionTestUtils.setField(r, "id", ++ids);
		return r;
	}

	static List<ChargeRate> intraday() {
		Segment s = Segment.EQ_INTRADAY;
		return List.of(
				rate(s, "*", Component.BROKERAGE, Side.BOTH, "0.03", "0", "20", true, FROM),
				rate(s, "*", Component.STT, Side.SELL, "0.025", "0", null, false, FROM),
				rate(s, "NSE", Component.EXCHANGE, Side.BOTH, "0.00307", "0", null, true, FROM),
				rate(s, "BSE", Component.EXCHANGE, Side.BOTH, "0.00375", "0", null, true, FROM),
				rate(s, "*", Component.SEBI, Side.BOTH, "0.0001", "0", null, true, FROM),
				rate(s, "*", Component.STAMP, Side.BUY, "0.003", "0", null, false, FROM),
				rate(s, "NSE", Component.IPFT, Side.BOTH, "0.0000001", "0", null, true, FROM),
				rate(s, "*", Component.GST, Side.BOTH, "18", "0", null, false, FROM));
	}

	/** Shares bought with margin: a fill's rates, a day's interest (0.04%) and a pledge (₹15 and GST). */
	static List<ChargeRate> mtf() {
		Segment s = Segment.EQ_MTF;
		return List.of(
				rate(s, "*", Component.BROKERAGE, Side.BOTH, "0.3", "0", "20", true, FROM),
				rate(s, "*", Component.STT, Side.BOTH, "0.1", "0", null, false, FROM),
				rate(s, "*", Component.GST, Side.BOTH, "18", "0", null, false, FROM),
				rate(s, "*", Component.DP, Side.SELL, "0", "15.34", null, false, FROM),
				rate(s, "*", Component.INTEREST, Side.BOTH, "0.04", "0", null, false, FROM),
				rate(s, "*", Component.PLEDGE, Side.BOTH, "0", "15", null, true, FROM));
	}

	static List<ChargeRate> options() {
		Segment s = Segment.OPT;
		return List.of(
				rate(s, "*", Component.BROKERAGE, Side.BOTH, "0", "20", null, true, FROM),
				rate(s, "*", Component.STT, Side.SELL, "0.15", "0", null, false, FROM),
				rate(s, "NFO", Component.EXCHANGE, Side.BOTH, "0.03553", "0", null, true, FROM),
				rate(s, "BFO", Component.EXCHANGE, Side.BOTH, "0.0325", "0", null, true, FROM),
				rate(s, "*", Component.SEBI, Side.BOTH, "0.0001", "0", null, true, FROM),
				rate(s, "*", Component.STAMP, Side.BUY, "0.003", "0", null, false, FROM),
				rate(s, "NFO", Component.IPFT, Side.BOTH, "0.0000001", "0", null, true, FROM),
				rate(s, "*", Component.GST, Side.BOTH, "18", "0", null, false, FROM));
	}

	static List<ChargeRate> delivery() {
		Segment s = Segment.EQ_DELIVERY;
		return List.of(
				rate(s, "*", Component.STT, Side.BOTH, "0.1", "0", null, false, FROM),
				rate(s, "NSE", Component.EXCHANGE, Side.BOTH, "0.00307", "0", null, true, FROM),
				rate(s, "*", Component.SEBI, Side.BOTH, "0.0001", "0", null, true, FROM),
				rate(s, "*", Component.STAMP, Side.BUY, "0.015", "0", null, false, FROM),
				rate(s, "*", Component.DP, Side.SELL, "0", "15.34", null, false, FROM),
				rate(s, "*", Component.GST, Side.BOTH, "18", "0", null, false, FROM));
	}
}
