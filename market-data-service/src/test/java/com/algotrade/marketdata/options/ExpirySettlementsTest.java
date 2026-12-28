package com.algotrade.marketdata.options;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Candles;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.kite.KiteFeed;
import com.algotrade.marketdata.options.ExpirySettlements.Rule;
import com.algotrade.marketdata.options.ExpirySettlements.Type;
import com.algotrade.marketdata.port.CandleHistory;

class ExpirySettlementsTest {

	static final LocalDate EXPIRY = LocalDate.parse("2026-12-29");

	final TestClock clock = new TestClock("2026-12-30T09:00:00");
	final List<String> asked = new ArrayList<>();
	/** The day candles the history gives, by instrument. */
	final Map<String, List<Candle>> days = new java.util.HashMap<>();

	final CandleHistory history = (long userId, String name, Interval interval, LocalDateTime from, LocalDateTime to,
			boolean continuous) -> {
		asked.add(name + " " + interval + " " + from + " " + to);
		return new Candles("ZERODHA", name, interval.wire(), continuous, days.getOrDefault(name, List.of()), false);
	};

	final ExpirySettlements settlements = new ExpirySettlements(KiteFeed.BROKER, history, new MarketDataProperties.Options(0.065, 15, 50,
			Map.of("NIFTY", "NSE:NIFTY 50", "SENSEX", "BSE:SENSEX"),
			Map.of("NFO", java.time.LocalTime.of(15, 30), "BFO", java.time.LocalTime.of(15, 30)), Map.of(),
			java.time.Duration.ofMinutes(3), java.time.Duration.ofMinutes(1)), clock);

	static Candle day(String localDate, String close) {
		long time = LocalDate.parse(localDate).atStartOfDay(TestClock.IST).toEpochSecond();
		BigDecimal c = new BigDecimal(close);
		return new Candle(time, c, c, c, c, 0, null);
	}

	static Instrument listed(String exchange, String symbol, String name, String type) {
		boolean derivative = !"EQ".equals(type);
		return new Instrument(1, exchange, symbol, name, type, exchange, derivative ? EXPIRY : null,
				Instrument.FUTURE.equals(type) || !derivative ? null : new BigDecimal("24000"), new BigDecimal("0.05"),
				derivative ? 75 : 1);
	}

	@Test
	void anIndexContractSettlesInCashOnTheIndexsClose() {
		assertThat(settlements.rule(listed("NFO", "NIFTY26DEC24000CE", "NIFTY", "CE")))
				.contains(new Rule(Type.CASH, "NSE:NIFTY 50"));
		assertThat(settlements.rule(listed("NFO", "NIFTY26DECFUT", "NIFTY", "FUT")))
				.contains(new Rule(Type.CASH, "NSE:NIFTY 50"));
		assertThat(settlements.rule(listed("BFO", "SENSEX26DEC80000PE", "SENSEX", "PE")))
				.contains(new Rule(Type.CASH, "BSE:SENSEX"));
	}

	@Test
	void aStockContractIsDeliveredAtTheStocksClose() {
		assertThat(settlements.rule(listed("NFO", "INFY26DEC1500CE", "INFY", "CE")))
				.contains(new Rule(Type.PHYSICAL, "NSE:INFY"));
		assertThat(settlements.rule(listed("BFO", "RELIANCE26DECFUT", "RELIANCE", "FUT")))
				.contains(new Rule(Type.PHYSICAL, "BSE:RELIANCE"));
	}

	@Test
	void currencyContractsSettleInCashCommodityOnesAndSharesHaveNoRule() {
		assertThat(settlements.rule(listed("CDS", "USDINR26DECFUT", "USDINR", "FUT"))).contains(new Rule(Type.CASH, null));
		assertThat(settlements.rule(listed("MCX", "CRUDEOIL26DECFUT", "CRUDEOIL", "FUT"))).isEmpty();
		assertThat(settlements.rule(listed("NSE", "INFY", "INFOSYS", "EQ"))).isEmpty();
	}

	@Test
	void theCloseOfAFinishedDayIsTheBrokersDayCandle() {
		days.put("NSE:NIFTY 50", List.of(day("2026-12-29", "24187.35")));

		var c = settlements.close(7, "nse:nifty 50", EXPIRY);

		assertThat(c.known()).isTrue();
		assertThat(c.verified()).isTrue();
		assertThat(c.price()).isEqualByComparingTo("24187.35");
		assertThat(c.instrument()).isEqualTo("NSE:NIFTY 50");
		assertThat(c.source()).contains("Zerodha day close");
		assertThat(asked).containsExactly("NSE:NIFTY 50 DAY 2026-12-29T00:00 2026-12-30T00:00");
	}

	@Test
	void onTheDayItselfNothingIsKnownOrAsked() {
		clock.set("2026-12-29T23:59:00");

		var c = settlements.close(7, "NSE:NIFTY 50", EXPIRY);

		assertThat(c.known()).isFalse();
		assertThat(c.verified()).isFalse();
		assertThat(c.price()).isNull();
		assertThat(c.note()).contains("once that day is over");
		assertThat(asked).isEmpty();
	}

	@Test
	void aDayWithoutItsCloseIsNotKnownAndAnotherDaysCloseIsNeverUsed() {
		days.put("NSE:NIFTY 50", List.of(day("2026-12-28", "24000")));

		var c = settlements.close(7, "NSE:NIFTY 50", EXPIRY);

		assertThat(c.known()).isFalse();
		assertThat(c.note()).contains("No close for NSE:NIFTY 50 on 2026-12-29");
	}

	@Test
	void onlyCashMarketInstrumentsHaveASettlementPrice() {
		assertThatThrownBy(() -> settlements.close(7, "NFO:NIFTY26DECFUT", EXPIRY))
				.isInstanceOfSatisfying(MarketDataException.class,
						e -> assertThat(e.reason()).isEqualTo(MarketDataException.Reason.INVALID))
				.hasMessageContaining("NSE or BSE");
		assertThatThrownBy(() -> settlements.close(7, "INFY", EXPIRY)).isInstanceOf(MarketDataException.class);
		assertThatThrownBy(() -> settlements.close(7, "NSE:INFY", null)).isInstanceOf(MarketDataException.class);
		assertThat(asked).isEmpty();
	}
}
