package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;

/** What a plan keeps of its contract, and what the contract is worth at a settlement price. */
class InstrumentSnapshotTest {

	static final LocalDate EXPIRY = LocalDate.parse("2026-12-29");
	static final Instant NOW = Instant.parse("2026-12-26T05:00:00Z");

	static InstrumentView listed(String symbol, String name, String type, String strike, String settlement, String spot) {
		return new InstrumentView("NFO:" + symbol, "NFO", symbol, name, type, "NFO-OPT", EXPIRY,
				strike == null ? null : new BigDecimal(strike), new BigDecimal("0.05"), 75, settlement, spot,
				null, null, null, null, null);
	}

	@Test
	void theListsItemIsKeptAsItWasWithHowItSettles() {
		var s = InstrumentSnapshot.of(listed("NIFTY26D2924100CE", "NIFTY", "CE", "24100", "CASH", "NSE:NIFTY 50"),
				"zerodha", NOW).orElseThrow();

		assertThat(s).isEqualTo(new InstrumentSnapshot("ZERODHA", NOW, "NIFTY", "CE", EXPIRY, new BigDecimal("24100"), 75,
				SettlementType.CASH, "NSE:NIFTY 50"));
		assertThat(s.isOption()).isTrue();
		assertThat(s.physical()).isFalse();
	}

	@Test
	void aStockContractIsPhysicalAndAFutureHasNoStrike() {
		var stock = InstrumentSnapshot.of(listed("INFY26DECFUT", "INFY", "FUT", "0", "PHYSICAL", "NSE:INFY"), "ZERODHA",
				NOW).orElseThrow();

		assertThat(stock.physical()).isTrue();
		assertThat(stock.strike()).isNull();
		assertThat(stock.isOption()).isFalse();
	}

	@Test
	void sharesAndIncompleteItemsHaveNoSnapshot() {
		InstrumentView shares = new InstrumentView("NSE:INFY", "NSE", "INFY", "INFOSYS", "EQ", "NSE", null, null,
				new BigDecimal("0.05"), 1);

		assertThat(InstrumentSnapshot.of(shares, "ZERODHA", NOW)).isEmpty();
		assertThat(InstrumentSnapshot.of(listed("X", "NIFTY", "CE", null, "CASH", "NSE:NIFTY 50"), "ZERODHA", NOW)).isEmpty();
		assertThat(InstrumentSnapshot.of(null, "ZERODHA", NOW)).isEmpty();
	}

	@Test
	void aListWithoutASettlementRuleKeepsNoneAndNoSpot() {
		var s = InstrumentSnapshot.of(listed("CRUDEOIL26DECFUT", "CRUDEOIL", "FUT", null, null, "MCX:CRUDEOIL"), "ZERODHA",
				NOW).orElseThrow();

		assertThat(s.settlement()).isNull();
		assertThat(s.settlementSpot()).isNull();
	}

	@Test
	void optionsAreWorthTheirIntrinsicValueAndFuturesThePrice() {
		var call = new InstrumentSnapshot("ZERODHA", NOW, "NIFTY", "CE", EXPIRY, new BigDecimal("24100"), 75,
				SettlementType.CASH, "NSE:NIFTY 50");
		var put = new InstrumentSnapshot("ZERODHA", NOW, "NIFTY", "PE", EXPIRY, new BigDecimal("24100"), 75,
				SettlementType.CASH, "NSE:NIFTY 50");
		var future = new InstrumentSnapshot("ZERODHA", NOW, "NIFTY", "FUT", EXPIRY, null, 75, SettlementType.CASH,
				"NSE:NIFTY 50");

		assertThat(call.valueAt(new BigDecimal("24187.35"))).isEqualByComparingTo("87.35");
		assertThat(call.valueAt(new BigDecimal("24000"))).isEqualByComparingTo("0");
		assertThat(put.valueAt(new BigDecimal("24000"))).isEqualByComparingTo("100");
		assertThat(put.valueAt(new BigDecimal("24187.35"))).isEqualByComparingTo("0");
		assertThat(future.valueAt(new BigDecimal("24187.35"))).isEqualByComparingTo("24187.35");
	}

	@Test
	void aSnapshotIsComplete() {
		assertThatThrownBy(() -> new InstrumentSnapshot("ZERODHA", NOW, "NIFTY", "CE", null, BigDecimal.TEN, 75, null, null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new InstrumentSnapshot("ZERODHA", NOW, "NIFTY", "XX", EXPIRY, BigDecimal.TEN, 75, null, null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new InstrumentSnapshot("ZERODHA", NOW, "NIFTY", "PE", EXPIRY, null, 75, null, null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new InstrumentSnapshot(null, NOW, "NIFTY", "FUT", EXPIRY, null, 75, null, null))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
