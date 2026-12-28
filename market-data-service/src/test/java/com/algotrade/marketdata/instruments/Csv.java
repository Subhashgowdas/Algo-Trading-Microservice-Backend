package com.algotrade.marketdata.instruments;

import java.io.StringReader;
import java.util.List;

import com.algotrade.marketdata.kite.InstrumentCsv;

/** A small Kite instrument list for tests: indices, stocks, NIFTY futures and two NIFTY expiries, a CRUDEOIL chain. */
public final class Csv {

	public static final String HEADER = "instrument_token,exchange_token,tradingsymbol,name,last_price,expiry,strike,"
			+ "tick_size,lot_size,instrument_type,segment,exchange";

	public static final String TEXT = HEADER + "\n"
			+ "256265,1001,NIFTY 50,NIFTY 50,0,,0,0,0,EQ,INDICES,NSE\n"
			+ "260105,1016,NIFTY BANK,NIFTY BANK,0,,0,0,0,EQ,INDICES,NSE\n"
			+ "408065,1594,INFY,INFOSYS,0,,0,0.05,1,EQ,NSE,NSE\n"
			+ "12345601,48225,NIFTY26DECFUT,NIFTY,0,2026-12-29,0,0.1,75,FUT,NFO-FUT,NFO\n"
			+ "12345602,48226,NIFTY27JANFUT,NIFTY,0,2027-01-26,0,0.1,75,FUT,NFO-FUT,NFO\n"
			+ "20000001,1,NIFTY26D3123900CE,NIFTY,0,2026-12-31,23900,0.05,75,CE,NFO-OPT,NFO\n"
			+ "20000002,2,NIFTY26D3123900PE,NIFTY,0,2026-12-31,23900,0.05,75,PE,NFO-OPT,NFO\n"
			+ "20000003,3,NIFTY26D3124000CE,NIFTY,0,2026-12-31,24000,0.05,75,CE,NFO-OPT,NFO\n"
			+ "20000004,4,NIFTY26D3124000PE,NIFTY,0,2026-12-31,24000,0.05,75,PE,NFO-OPT,NFO\n"
			+ "20000005,5,NIFTY26D3124100CE,NIFTY,0,2026-12-31,24100,0.05,75,CE,NFO-OPT,NFO\n"
			+ "20000006,6,NIFTY26D3124100PE,NIFTY,0,2026-12-31,24100,0.05,75,PE,NFO-OPT,NFO\n"
			+ "20000007,7,NIFTY26D3124200CE,NIFTY,0,2026-12-31,24200,0.05,75,CE,NFO-OPT,NFO\n"
			+ "20000008,8,NIFTY26D3124200PE,NIFTY,0,2026-12-31,24200,0.05,75,PE,NFO-OPT,NFO\n"
			+ "20000009,9,NIFTY26D3124300CE,NIFTY,0,2026-12-31,24300,0.05,75,CE,NFO-OPT,NFO\n"
			+ "20000010,10,NIFTY26D3124300PE,NIFTY,0,2026-12-31,24300,0.05,75,PE,NFO-OPT,NFO\n"
			+ "20000011,11,NIFTY27JAN24000CE,NIFTY,0,2027-01-26,24000,0.05,75,CE,NFO-OPT,NFO\n"
			+ "20000012,12,NIFTY27JAN24000PE,NIFTY,0,2027-01-26,24000,0.05,75,PE,NFO-OPT,NFO\n"
			+ "20000013,13,NIFTY26D1624000CE,NIFTY,0,2026-12-16,24000,0.05,75,CE,NFO-OPT,NFO\n"
			+ "30000001,1,CRUDEOIL27JANFUT,CRUDEOIL,0,2027-01-19,0,1,100,FUT,MCX-FUT,MCX\n"
			+ "30000002,2,CRUDEOIL27JAN6000CE,CRUDEOIL,0,2027-01-15,6000,0.1,100,CE,MCX-OPT,MCX\n"
			+ "30000003,3,CRUDEOIL27JAN6000PE,CRUDEOIL,0,2027-01-15,6000,0.1,100,PE,MCX-OPT,MCX\n"
			+ "bad,row\n";

	private Csv() {}

	public static List<Instrument> rows() {
		try {
			return InstrumentCsv.parse(new StringReader(TEXT)).rows();
		} catch (java.io.IOException e) {
			throw new IllegalStateException(e);
		}
	}

	/** An index of these rows, loaded through a simulated Kite. */
	public static InstrumentIndex index(java.time.Clock clock) {
		return InstrumentIndexTest.index(InstrumentIndexTest.loader(TEXT), clock);
	}

	/** An index snapshot of these rows. */
	public static InstrumentList snapshot() {
		return InstrumentIndex.index(rows(), java.time.Instant.parse("2026-12-23T03:30:00Z"), java.time.LocalDate.of(2026, 12, 23));
	}
}
