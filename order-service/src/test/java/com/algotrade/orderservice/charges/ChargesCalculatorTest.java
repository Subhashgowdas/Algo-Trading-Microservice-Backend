package com.algotrade.orderservice.charges;

import static com.algotrade.orderservice.charges.Rates.FROM;
import static com.algotrade.orderservice.charges.Rates.rate;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.charges.ChargeRate.Component;
import com.algotrade.orderservice.charges.ChargeRate.Side;
import com.algotrade.orderservice.charges.ChargesCalculator.Breakdown;
import com.algotrade.orderservice.trading.OrderSide;

/** The charges of one fill, to the paisa, worked out by hand from the seeded Zerodha rates. */
class ChargesCalculatorTest {

	private static Breakdown charges(List<ChargeRate> rates, OrderSide side, String exchange, int qty, String price,
			boolean dpDue) {
		return ChargesCalculator.calculate(ChargesCalculator.pick(rates, side, exchange), qty, new BigDecimal(price), dpDue);
	}

	@Test
	void anIntradayBuyOnNse() {
		// Turnover 1,00,000: brokerage 0.03% = 30, capped at 20; exchange 3.07; SEBI 0.10; stamp 3.00;
		// IPFT 0.0001 rounds to 0; GST 18% of 23.17 = 4.17. No STT on an intraday buy.
		Breakdown b = charges(Rates.intraday(), OrderSide.BUY, "NSE", 100, "1000", false);

		assertThat(b.turnover()).isEqualByComparingTo("100000");
		assertThat(b.brokerage()).isEqualByComparingTo("20.00");
		assertThat(b.stt()).isEqualByComparingTo("0");
		assertThat(b.exchange()).isEqualByComparingTo("3.07");
		assertThat(b.sebi()).isEqualByComparingTo("0.10");
		assertThat(b.stamp()).isEqualByComparingTo("3.00");
		assertThat(b.ipft()).isEqualByComparingTo("0");
		assertThat(b.gst()).isEqualByComparingTo("4.17");
		assertThat(b.total()).isEqualByComparingTo("30.34");
	}

	@Test
	void anIntradaySellPaysSttAndNoStamp() {
		// Turnover 1,01,000: brokerage 20 (cap); STT 0.025% = 25.25; exchange 3.10; SEBI 0.10; GST 18% of 23.20 = 4.18.
		Breakdown b = charges(Rates.intraday(), OrderSide.SELL, "NSE", 100, "1010", false);

		assertThat(b.stt()).isEqualByComparingTo("25.25");
		assertThat(b.stamp()).isEqualByComparingTo("0");
		assertThat(b.exchange()).isEqualByComparingTo("3.10");
		assertThat(b.gst()).isEqualByComparingTo("4.18");
		assertThat(b.total()).isEqualByComparingTo("52.63");
	}

	@Test
	void aSmallIntradayTradePaysThePercentNotTheCap() {
		// Turnover 10,000: brokerage 0.03% = 3.00, under the 20 cap.
		Breakdown b = charges(Rates.intraday(), OrderSide.BUY, "NSE", 10, "1000", false);

		assertThat(b.brokerage()).isEqualByComparingTo("3.00");
	}

	@Test
	void anOptionBuyOnNfoPaysAFlatBrokerageOnThePremium() {
		// Premium 7,500: brokerage 20 flat; exchange 0.03553% = 2.66; SEBI 0.01; stamp 0.225 -> 0.23;
		// GST 18% of 22.67 = 4.08.
		Breakdown b = charges(Rates.options(), OrderSide.BUY, "NFO", 75, "100", false);

		assertThat(b.brokerage()).isEqualByComparingTo("20.00");
		assertThat(b.exchange()).isEqualByComparingTo("2.66");
		assertThat(b.sebi()).isEqualByComparingTo("0.01");
		assertThat(b.stamp()).isEqualByComparingTo("0.23");
		assertThat(b.gst()).isEqualByComparingTo("4.08");
		assertThat(b.total()).isEqualByComparingTo("26.98");
	}

	@Test
	void anOptionOnBfoTakesBfosExchangeRate() {
		Breakdown b = charges(Rates.options(), OrderSide.BUY, "BFO", 75, "100", false);

		assertThat(b.exchange()).isEqualByComparingTo("2.44"); // 7,500 x 0.0325% = 2.4375
		assertThat(b.ipft()).isEqualByComparingTo("0"); // no BFO IPFT row
	}

	@Test
	void dpIsChargedOnlyWhenDue() {
		Breakdown first = charges(Rates.delivery(), OrderSide.SELL, "NSE", 10, "1500", true);
		Breakdown again = charges(Rates.delivery(), OrderSide.SELL, "NSE", 10, "1500", false);

		assertThat(first.dp()).isEqualByComparingTo("15.34");
		assertThat(again.dp()).isEqualByComparingTo("0");
		assertThat(first.total().subtract(again.total())).isEqualByComparingTo("15.34"); // DP carries no more GST
	}

	@Test
	void anExchangesOwnRateBeatsTheRateForEveryExchange() {
		ChargeRate every = rate(Segment.EQ_INTRADAY, "*", Component.EXCHANGE, Side.BOTH, "0.01", "0", null, true, FROM);
		ChargeRate nse = rate(Segment.EQ_INTRADAY, "NSE", Component.EXCHANGE, Side.BOTH, "0.00307", "0", null, true,
				FROM.minus(Duration.ofDays(30)));

		assertThat(ChargesCalculator.pick(List.of(every, nse), OrderSide.BUY, "NSE")).containsEntry(Component.EXCHANGE, nse);
		assertThat(ChargesCalculator.pick(List.of(every, nse), OrderSide.BUY, "BSE")).containsEntry(Component.EXCHANGE, every);
	}

	@Test
	void theNewestRateWinsAndOneSidedRatesFitOnlyTheirSide() {
		ChargeRate old = rate(Segment.EQ_INTRADAY, "*", Component.STT, Side.SELL, "0.025", "0", null, false,
				FROM.minus(Duration.ofDays(30)));
		ChargeRate now = rate(Segment.EQ_INTRADAY, "*", Component.STT, Side.SELL, "0.03", "0", null, false, FROM);

		Map<Component, ChargeRate> sell = ChargesCalculator.pick(List.of(old, now), OrderSide.SELL, "NSE");
		Map<Component, ChargeRate> buy = ChargesCalculator.pick(List.of(old, now), OrderSide.BUY, "NSE");

		assertThat(sell).containsEntry(Component.STT, now);
		assertThat(buy).isEmpty();
	}

	@Test
	void theRatesUsedAreListed() {
		Breakdown b = charges(Rates.intraday(), OrderSide.BUY, "NSE", 100, "1000", false);

		// brokerage, exchange (NSE), SEBI, stamp, IPFT, GST: not STT (sell) nor BSE's exchange rate
		assertThat(b.rateIds()).hasSize(6);
	}

	@Test
	void segmentsFollowTheExchangeContractAndProduct() {
		assertThat(Segment.of("NSE:INFY", com.algotrade.orderservice.broker.model.Product.MIS)).isEqualTo(Segment.EQ_INTRADAY);
		assertThat(Segment.of("BSE:INFY", com.algotrade.orderservice.broker.model.Product.CNC)).isEqualTo(Segment.EQ_DELIVERY);
		assertThat(Segment.of("NFO:NIFTY26DECFUT", null)).isEqualTo(Segment.FUT);
		assertThat(Segment.of("NFO:NIFTY26DEC24000CE", null)).isEqualTo(Segment.OPT);
		assertThat(Segment.of("MCX:CRUDEOIL26DECFUT", null)).isEqualTo(Segment.COM_FUT);
		assertThat(Segment.of("CDS:USDINR26DEC84PE", null)).isEqualTo(Segment.CUR_OPT);
		assertThat(Segment.of("NFO:NIFTY", null)).isNull();
		assertThat(Segment.of("XYZ:INFY", null)).isNull();
	}
}
