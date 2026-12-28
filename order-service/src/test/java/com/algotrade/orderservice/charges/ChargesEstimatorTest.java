package com.algotrade.orderservice.charges;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.charges.ChargesEstimator.Estimate;
import com.algotrade.orderservice.charges.ChargesEstimator.Request;
import com.algotrade.orderservice.contracts.ContractSpecs;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentService;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.TradingException;

/** Pre-trade charges: both legs, breakeven, P&L, same-day delivery and DP, with the seeded rates. */
class ChargesEstimatorTest {

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final ChargeRateRepository rates = mock(ChargeRateRepository.class);
	private final List<ChargeRate> table = new ArrayList<>();
	private final ChargeRateBook book = new ChargeRateBook(rates, clock);
	private final BrokerRegistry brokers = TestBrokers.registry(TestBrokers.paper("ZERODHA"));
	private final ContractSpecs contracts = mock(ContractSpecs.class);
	private final InstrumentService instruments = mock(InstrumentService.class);
	private ChargesEstimator estimator;

	@BeforeEach
	void setUp() {
		table.addAll(Rates.intraday());
		table.addAll(Rates.delivery());
		table.addAll(Rates.options());
		table.addAll(Rates.mtf());
		table.add(Rates.rate(Segment.OPT_EXERCISE, "*", ChargeRate.Component.STT, ChargeRate.Side.BUY, "0.15", "0", null,
				false, Rates.FROM));
		table.add(Rates.rate(Segment.COM_FUT, "*", ChargeRate.Component.BROKERAGE, ChargeRate.Side.BOTH, "0.03", "0", "20",
				true, Rates.FROM));
		table.add(Rates.rate(Segment.COM_FUT, "*", ChargeRate.Component.STT, ChargeRate.Side.SELL, "0.01", "0", null,
				false, Rates.FROM));
		when(rates.findAll()).thenAnswer(call -> List.copyOf(table));
		when(contracts.contract(anyLong(), anyString(), anyString())).thenReturn(Contract.PLAIN);
		when(instruments.find(eq("ZERODHA"), eq("NFO"), anyString())).thenAnswer(call -> {
			String symbol = call.getArgument(2);
			return Optional.of(new InstrumentView("NFO:" + symbol, "NFO", symbol, "NIFTY", symbol.substring(symbol.length() - 2),
					"NFO-OPT", null, new BigDecimal("24100"), new BigDecimal("0.05"), 75));
		});
		estimator = new ChargesEstimator(book, new MtfRates(book), brokers, contracts, instruments, clock);
	}

	private Estimate estimate(String broker, String instrument, Product product, OrderSide side, int qty, String entry,
			String exit, boolean sameDay) {
		return estimator.estimate(1, new Request(broker, instrument, product, side, qty, new BigDecimal(entry),
				exit == null ? null : new BigDecimal(exit), sameDay));
	}

	@Test
	void optionRoundTripGivesBothLegsBreakevenAndNet() {
		Estimate e = estimate("ZERODHA", "nfo:NIFTY26D3124100CE", null, OrderSide.BUY, 75, "100", "120", false);

		assertThat(e.segment()).isEqualTo(Segment.OPT);
		assertThat(e.product()).isEqualTo(Product.NRML);
		// buy 7500: 20 brokerage + 2.66 exchange + 0.01 SEBI + 0.23 stamp + 4.08 GST
		assertThat(e.entry().total()).isEqualByComparingTo("26.98");
		assertThat(e.entry().stt()).isEqualByComparingTo("0");
		// sell 9000: 20 + 13.50 STT + 3.20 exchange + 0.01 SEBI + 4.18 GST
		assertThat(e.exit().stt()).isEqualByComparingTo("13.50");
		assertThat(e.exit().total()).isEqualByComparingTo("40.89");
		assertThat(e.total()).isEqualByComparingTo("67.87");
		assertThat(e.grossPnl()).isEqualByComparingTo("1500.00");
		assertThat(e.netPnl()).isEqualByComparingTo("1432.13");
		assertThat(e.breakeven()).isEqualByComparingTo("100.87");
		assertThat(e.breakevenPoints()).isEqualByComparingTo("0.87");
		assertThat(e.notes()).anyMatch(n -> n.contains("Held to expiry"));
	}

	@Test
	void breakevenCoversEveryCharge() {
		Estimate e = estimate("ZERODHA", "NFO:NIFTY26D3124100CE", null, OrderSide.BUY, 75, "100", null, false);
		Estimate at = estimate("ZERODHA", "NFO:NIFTY26D3124100CE", null, OrderSide.BUY, 75, "100",
				e.breakeven().toPlainString(), false);
		Estimate below = estimate("ZERODHA", "NFO:NIFTY26D3124100CE", null, OrderSide.BUY, 75, "100",
				e.breakeven().subtract(new BigDecimal("0.01")).toPlainString(), false);

		assertThat(e.grossPnl()).isNull();
		assertThat(e.notes()).anyMatch(n -> n.contains("breakeven price"));
		assertThat(at.netPnl().signum()).isGreaterThanOrEqualTo(0);
		assertThat(below.netPnl().signum()).isNegative();
	}

	@Test
	void shortOptionBreakevenIsBelowTheEntry() {
		Estimate e = estimate("ZERODHA", "NFO:NIFTY26D3124100PE", null, OrderSide.SELL, 75, "100", "80", false);

		assertThat(e.entry().stt()).isEqualByComparingTo("11.25");
		assertThat(e.exit().stt()).isEqualByComparingTo("0");
		assertThat(e.breakeven()).isLessThan(new BigDecimal("100"));
		assertThat(e.grossPnl()).isEqualByComparingTo("1500.00");
	}

	@Test
	void deliveryHeldOvernightPaysDpOnTheSell() {
		Estimate e = estimate("ZERODHA", "NSE:INFY", null, OrderSide.BUY, 10, "1500", "1550", false);

		assertThat(e.product()).isEqualTo(Product.CNC);
		assertThat(e.segment()).isEqualTo(Segment.EQ_DELIVERY);
		assertThat(e.sameDay()).isFalse();
		assertThat(e.entry().dp()).isEqualByComparingTo("0");
		assertThat(e.exit().dp()).isEqualByComparingTo("15.34");
		assertThat(e.entry().stt()).isEqualByComparingTo("15.00");
	}

	@Test
	void deliveryClosedTheSameDayIsChargedAsIntraday() {
		Estimate e = estimate("ZERODHA", "NSE:INFY", Product.CNC, OrderSide.BUY, 10, "1500", "1550", true);

		assertThat(e.sameDay()).isTrue();
		assertThat(e.exit().dp()).isEqualByComparingTo("0");
		// intraday: 0.03% brokerage of 15000 = 4.50; STT only on the sell, 0.025%
		assertThat(e.entry().brokerage()).isEqualByComparingTo("4.50");
		assertThat(e.entry().stt()).isEqualByComparingTo("0");
		assertThat(e.exit().stt()).isEqualByComparingTo("3.88");
		assertThat(e.notes()).anyMatch(n -> n.contains("same day"));
	}

	@Test
	void sharesHeldWithMtfAddTheirInterestAndPledging() {
		// 10 at ₹1,500 = ₹15,000, of which ₹5,000 is the trader's own: 0.04% of ₹10,000 is ₹4 a day
		Estimate e = estimator.estimate(1, new Request("ZERODHA", "NSE:INFY", Product.MTF, OrderSide.BUY, 10,
				new BigDecimal("1500"), new BigDecimal("1550"), false, null, 5, new BigDecimal("5000")));
		Estimate delivery = estimate("ZERODHA", "NSE:INFY", Product.MTF, OrderSide.BUY, 10, "1500", "1550", false);

		assertThat(e.segment()).isEqualTo(Segment.EQ_MTF);
		assertThat(e.entry().brokerage()).isEqualByComparingTo("20"); // 0.3% is ₹45: capped
		assertThat(e.holding().borrowed()).isEqualByComparingTo("10000");
		assertThat(e.holding().interest()).isEqualByComparingTo("20.00");
		assertThat(e.holding().pledge()).isEqualByComparingTo("35.40"); // ₹15 + GST, there and back
		assertThat(e.total()).isEqualByComparingTo(e.entry().total().add(e.exit().total()).add(new BigDecimal("55.40")));
		assertThat(e.netPnl()).isEqualByComparingTo(e.grossPnl().subtract(e.total()));
		assertThat(delivery.holding().interest()).isEqualByComparingTo("0"); // the days were not said
	}

	@Test
	void misIsIntradayAndPaperUsesItsFeedRates() {
		Estimate e = estimate("paper", "NSE:INFY", Product.MIS, OrderSide.BUY, 10, "1500", "1510", false);

		assertThat(e.broker()).isEqualTo("PAPER");
		assertThat(e.ratesBroker()).isEqualTo("ZERODHA");
		assertThat(e.segment()).isEqualTo(Segment.EQ_INTRADAY);
		assertThat(e.sameDay()).isTrue();
		assertThat(e.notes()).anyMatch(n -> n.contains("Paper is charged with Zerodha"));
	}

	private Estimate expiry(OrderSide side, String instrument, String entry, String settle) {
		return estimator.estimate(1, new Request("ZERODHA", instrument, null, side, 75, new BigDecimal(entry), null, false,
				new BigDecimal(settle), null, null));
	}

	@Test
	void boughtOptionInTheMoneyAtExpiryPaysSttOnItsIntrinsicValue() {
		Estimate e = expiry(OrderSide.BUY, "NFO:NIFTY26D3124100CE", "100", "24250");

		assertThat(e.atExpiry()).isTrue();
		assertThat(e.intrinsic()).isEqualByComparingTo("150");
		// 150 x 75 = 11250 settled; STT 0.15% = 16.88; no brokerage, no exit trade
		assertThat(e.exit().turnover()).isEqualByComparingTo("11250.00");
		assertThat(e.exit().stt()).isEqualByComparingTo("16.88");
		assertThat(e.exit().brokerage()).isEqualByComparingTo("0");
		assertThat(e.grossPnl()).isEqualByComparingTo("3750.00");
		assertThat(e.netPnl()).isEqualByComparingTo(e.grossPnl().subtract(e.total()));
		assertThat(e.breakeven()).isGreaterThan(new BigDecimal("24200"));
		assertThat(e.notes()).anyMatch(n -> n.contains("Held to expiry"));
	}

	@Test
	void outOfTheMoneyOrSoldOptionsPayNothingMoreAtExpiry() {
		Estimate worthless = expiry(OrderSide.BUY, "NFO:NIFTY26D3124100CE", "100", "24000");
		Estimate shortPut = expiry(OrderSide.SELL, "NFO:NIFTY26D3124100PE", "100", "24050");

		assertThat(worthless.intrinsic()).isEqualByComparingTo("0");
		assertThat(worthless.exit().total()).isEqualByComparingTo("0");
		assertThat(worthless.grossPnl()).isEqualByComparingTo("-7500.00");
		assertThat(shortPut.intrinsic()).isEqualByComparingTo("50");
		assertThat(shortPut.exit().total()).isEqualByComparingTo("0");
		assertThat(shortPut.grossPnl()).isEqualByComparingTo("3750.00");
		// a short put loses below strike - premium + charges per unit (about 0.51)
		assertThat(shortPut.breakeven()).isGreaterThan(new BigDecimal("24000")).isLessThan(new BigDecimal("24001"));
	}

	@Test
	void commodityValuesCountTheMultiplier() {
		when(contracts.contract(1, "ZERODHA", "MCX:CRUDEOIL26JANFUT"))
				.thenReturn(new Contract(new BigDecimal("100"), 10, "CRUDEOIL on MCX", null));
		Estimate e = estimate("ZERODHA", "MCX:CRUDEOIL26JANFUT", null, OrderSide.BUY, 12, "6000", "6010", false);

		assertThat(e.multiplier()).isEqualByComparingTo("100");
		assertThat(e.entry().turnover()).isEqualByComparingTo("7200000.00");
		assertThat(e.entry().brokerage()).isEqualByComparingTo("20.00");
		assertThat(e.exit().stt()).isEqualByComparingTo("721.20");
		assertThat(e.grossPnl()).isEqualByComparingTo("12000.00");
		assertThat(e.notes()).anyMatch(n -> n.contains("100 units")).anyMatch(n -> n.contains("freeze limit of 10"));

		when(contracts.contract(1, "ZERODHA", "MCX:GOLDM26FEBFUT"))
				.thenReturn(new Contract(null, null, null, "No contract multiplier for GOLDM on MCX."));
		assertThatThrownBy(() -> estimate("ZERODHA", "MCX:GOLDM26FEBFUT", null, OrderSide.BUY, 1, "70000", null, false))
				.hasFieldOrPropertyWithValue("code", "NO_MULTIPLIER");
	}

	@Test
	void refusesWhatItCannotPrice() {
		assertThatThrownBy(() -> estimator.estimate(1, new Request("ZERODHA", "NSE:INFY", null, OrderSide.BUY, 1,
				BigDecimal.TEN, null, false, new BigDecimal("1500"), null, null))).hasFieldOrPropertyWithValue("code", "INVALID_REQUEST");
		assertThatThrownBy(() -> estimate("ZERODHA", "NFO:NIFTY26DECFUT", null, OrderSide.BUY, 75, "24000", null, false))
				.isInstanceOf(TradingException.class).hasFieldOrPropertyWithValue("code", "NO_CHARGE_RATES");
		assertThatThrownBy(() -> estimate("ZERODHA", "NFO:NIFTY26D3124100CE", Product.CNC, OrderSide.BUY, 75, "100",
				null, false)).hasFieldOrPropertyWithValue("code", "INVALID_REQUEST");
		assertThatThrownBy(() -> estimate("ZERODHA", "INFY", null, OrderSide.BUY, 1, "100", null, false))
				.hasFieldOrPropertyWithValue("code", "INVALID_REQUEST");
		assertThatThrownBy(() -> estimate("ZERODHA", "NSE:INFY", null, OrderSide.BUY, 0, "100", null, false))
				.hasFieldOrPropertyWithValue("code", "INVALID_REQUEST");
		assertThatThrownBy(() -> estimate("ZERODHA", "NSE:INFY", null, OrderSide.BUY, 1, "0", null, false))
				.hasFieldOrPropertyWithValue("code", "INVALID_REQUEST");
		estimator = new ChargesEstimator(book, new MtfRates(book), TestBrokers.registry(TestBrokers.paper(null)), contracts, instruments, clock);
		assertThatThrownBy(() -> estimate("PAPER", "NSE:INFY", null, OrderSide.BUY, 1, "100", null, false))
				.hasFieldOrPropertyWithValue("code", "NO_CHARGE_RATES");
	}
}
