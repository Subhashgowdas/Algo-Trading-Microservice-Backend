package com.algotrade.orderservice.charges;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.broker.Product;
import com.algotrade.orderservice.charges.ChargesService.Recorded;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.BrokerOrder;
import com.algotrade.orderservice.trading.OrderSide;

/** The charges engine over in-memory tables: segments, rates, DP, and same-day delivery netting. */
class ChargesServiceTest {

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final ChargeRateRepository rates = mock(ChargeRateRepository.class);
	private final FillChargeRepository fillRepo = mock(FillChargeRepository.class);
	private final ChargeAdjustmentRepository adjustmentRepo = mock(ChargeAdjustmentRepository.class);
	private final PaperPrices paper = mock(PaperPrices.class);
	private final List<FillCharge> fills = new ArrayList<>();
	private final List<ChargeAdjustment> adjustments = new ArrayList<>();
	private final AtomicLong ids = new AtomicLong();
	private ChargesService service;

	@BeforeEach
	void setUp() {
		when(paper.feedCode()).thenReturn("ZERODHA");
		when(fillRepo.findByOrderId(anyLong()))
				.thenAnswer(call -> fills.stream().filter(f -> f.getOrderId() == (long) call.getArgument(0)).findFirst());
		when(fillRepo.save(any(FillCharge.class))).thenAnswer(call -> saved(fills, call.getArgument(0)));
		when(fillRepo.scripDay(anyLong(), anyString(), anyString(), any(), any())).thenAnswer(call -> {
			Instant from = call.getArgument(3);
			Instant to = call.getArgument(4);
			return fills.stream().filter(f -> f.getUserId() == (long) call.getArgument(0)
					&& f.getBrokerCode().equals(call.getArgument(1)) && f.getInstrument().equals(call.getArgument(2))
					&& !f.getFilledAt().isBefore(from) && f.getFilledAt().isBefore(to)).toList();
		});
		when(adjustmentRepo.save(any(ChargeAdjustment.class))).thenAnswer(call -> saved(adjustments, call.getArgument(0)));
		when(adjustmentRepo.findByOrderIdInOrderById(any())).thenAnswer(call -> {
			Collection<?> of = call.getArgument(0);
			return adjustments.stream().filter(a -> of.contains(a.getOrderId())).toList();
		});
		when(rates.findByBrokerCodeAndSegmentAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(anyString(),
				any(), any())).thenReturn(List.of());
		when(rates.findByBrokerCodeAndSegmentAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(eq("ZERODHA"),
				eq(Segment.EQ_INTRADAY), any())).thenReturn(Rates.intraday());
		when(rates.findByBrokerCodeAndSegmentAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(eq("ZERODHA"),
				eq(Segment.EQ_DELIVERY), any())).thenReturn(Rates.delivery());
		when(rates.findByBrokerCodeAndSegmentAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(eq("ZERODHA"),
				eq(Segment.OPT), any())).thenReturn(Rates.options());
		service = new ChargesService(rates, fillRepo, adjustmentRepo, paper, new TradingProperties(ZoneId.of("Asia/Kolkata")),
				clock);
	}

	private <T> T saved(List<T> table, T row) {
		ReflectionTestUtils.setField(row, "id", ids.incrementAndGet());
		table.add(row);
		return row;
	}

	private long orders = 100;

	private BrokerOrder filled(String broker, String instrument, Product product, OrderSide side, int qty, String price) {
		return filled(++orders, broker, instrument, product, side, qty, price, clock.instant());
	}

	static BrokerOrder filled(long id, String broker, String instrument, Product product, OrderSide side, int qty,
			String price, Instant at) {
		BrokerOrder o = BeanUtils.instantiateClass(BrokerOrder.class);
		ReflectionTestUtils.setField(o, "id", id);
		ReflectionTestUtils.setField(o, "planId", 50L + id);
		ReflectionTestUtils.setField(o, "userId", 7L);
		ReflectionTestUtils.setField(o, "brokerCode", broker);
		ReflectionTestUtils.setField(o, "instrument", instrument);
		ReflectionTestUtils.setField(o, "product", product);
		ReflectionTestUtils.setField(o, "side", side);
		ReflectionTestUtils.setField(o, "quantity", qty);
		ReflectionTestUtils.setField(o, "fillPrice", price == null ? null : new BigDecimal(price));
		ReflectionTestUtils.setField(o, "filledAt", at);
		return o;
	}

	private FillCharge fillOf(BrokerOrder o) {
		return fills.stream().filter(f -> f.getOrderId() == o.getId()).findFirst().orElseThrow();
	}

	private Recorded buy(int qty, String price) {
		return service.record(filled("PAPER", "NSE:INFY", Product.CNC, OrderSide.BUY, qty, price));
	}

	private Recorded sell(int qty, String price) {
		return service.record(filled("PAPER", "NSE:INFY", Product.CNC, OrderSide.SELL, qty, price));
	}

	// ---------------------------------------------------------------- one fill

	@Test
	void aPaperFillIsPricedWithTheFeedBrokersRates() {
		BrokerOrder o = filled("PAPER", "NSE:INFY", Product.MIS, OrderSide.BUY, 100, "1000");

		assertThat(service.record(o).total()).isEqualByComparingTo("30.34");
		FillCharge c = fillOf(o);
		assertThat(c.getBrokerCode()).isEqualTo("PAPER");
		assertThat(c.getRatesBroker()).isEqualTo("ZERODHA");
		assertThat(c.isRecorded()).isTrue();
		assertThat(c.getIntradayQuantity()).isZero();
	}

	@Test
	void aLiveFillIsPricedWithItsOwnBrokersRatesAtItsFillTime() {
		Instant at = Instant.parse("2026-12-23T04:00:00Z");
		BrokerOrder o = filled(1, "ZERODHA", "NFO:NIFTY26DEC24000CE", Product.NRML, OrderSide.BUY, 75, "100", at);

		assertThat(service.record(o).total()).isEqualByComparingTo("26.98");
		assertThat(fillOf(o).getFilledAt()).isEqualTo(at);
	}

	@Test
	void noRatesMeansNotRecordedNeverGuessed() {
		BrokerOrder o = filled("FYERS", "NSE:INFY", Product.MIS, OrderSide.BUY, 100, "1000");

		assertThat(service.record(o).total()).isNull();
		assertThat(fillOf(o).isRecorded()).isFalse();
		assertThat(fillOf(o).getNote()).contains("No FYERS rates");
	}

	@Test
	void anUnknownSegmentOrNoFeedBrokerIsNotRecorded() {
		assertThat(service.record(filled("ZERODHA", "XYZ:INFY", Product.CNC, OrderSide.BUY, 1, "10")).total()).isNull();
		when(paper.feedCode()).thenReturn(null);
		BrokerOrder o = filled("PAPER", "NSE:INFY", Product.MIS, OrderSide.BUY, 1, "10");
		assertThat(service.record(o).total()).isNull();
		assertThat(fillOf(o).getNote()).contains("no price feed broker");
	}

	@Test
	void aSecondCallGivesTheFirstAnswerAndNothingMore() {
		BrokerOrder b = filled("PAPER", "NSE:INFY", Product.CNC, OrderSide.BUY, 10, "1500.75");
		BrokerOrder s = filled("PAPER", "NSE:INFY", Product.CNC, OrderSide.SELL, 10, "1530");
		service.record(b);
		Recorded first = service.record(s);

		Recorded again = service.record(s);

		assertThat(again.total()).isEqualByComparingTo(first.total());
		assertThat(again.adjustments()).isEmpty();
		assertThat(fills).hasSize(2);
		assertThat(adjustments).hasSize(1);
	}

	// ---------------------------------------------------------------- delivery, no same-day match

	@Test
	void aDeliveryBuyPaysDeliveryChargesAndASellFromTheDematPaysDp() {
		Recorded b = buy(10, "1500.75");
		clock.advance(Duration.ofDays(1)); // sold the next day: delivered
		Recorded s = sell(10, "1530");

		assertThat(b.total()).isEqualByComparingTo("17.83");
		assertThat(s.total()).isEqualByComparingTo("31.22");
		assertThat(fills.get(1).getDpCharge()).isEqualByComparingTo("15.34");
		assertThat(fills).allMatch(f -> f.getIntradayQuantity() == 0);
		assertThat(adjustments).isEmpty();
	}

	@Test
	void dpIsTakenOncePerScripADay() {
		sell(10, "1500");
		sell(5, "1500");

		assertThat(fills.get(0).getDpCharge()).isEqualByComparingTo("15.34");
		assertThat(fills.get(1).getDpCharge()).isEqualByComparingTo("0");
	}

	// ---------------------------------------------------------------- same-day netting

	@Test
	void boughtAndSoldTheSameDayIsChargedAsIntraday() {
		Recorded b = buy(10, "1500.75");
		Recorded s = sell(10, "1530");

		// The buy paid delivery (17.83). The sell meets it: intraday, 9.82, no STT on the buy, no DP.
		assertThat(b.total()).isEqualByComparingTo("17.83");
		assertThat(s.total()).isEqualByComparingTo("9.82");
		FillCharge sold = fills.get(1);
		assertThat(sold.getIntradayQuantity()).isEqualTo(10);
		assertThat(sold.getDpCharge()).isEqualByComparingTo("0");
		assertThat(sold.getStt()).isEqualByComparingTo("3.83");
		assertThat(sold.getNote()).contains("10 of 10 charged as intraday");

		// The buy's row stays as it was; its correction makes it what an intraday buy pays (6.33).
		assertThat(fills.get(0).getTotal()).isEqualByComparingTo("17.83");
		assertThat(s.adjustments()).singleElement().satisfies(a -> {
			assertThat(a.getOrderId()).isEqualTo(fills.get(0).getOrderId());
			assertThat(a.getCausedByOrderId()).isEqualTo(sold.getOrderId());
			assertThat(a.getPlanId()).isEqualTo(fills.get(0).getPlanId());
			assertThat(a.getQuantity()).isEqualTo(10);
			assertThat(a.getBrokerage()).isEqualByComparingTo("4.50");
			assertThat(a.getStt()).isEqualByComparingTo("-15.01");
			assertThat(a.getStampDuty()).isEqualByComparingTo("-1.80");
			assertThat(a.getGst()).isEqualByComparingTo("0.81");
			assertThat(a.getDpCharge()).isEqualByComparingTo("0");
			assertThat(a.getTotal()).isEqualByComparingTo("-11.50");
		});
		// 17.83 + 9.82 - 11.50 = 16.15: what the same trade pays as MIS (6.33 + 9.82)
		assertThat(b.total().add(s.total()).add(s.adjustments().getFirst().getTotal())).isEqualByComparingTo("16.15");
	}

	@Test
	void soldFromTheDematAndBoughtBackTheSameDayGivesTheDpBack() {
		Recorded s = sell(10, "1530");
		Recorded b = buy(10, "1500");

		assertThat(s.total()).isEqualByComparingTo("31.22"); // delivery sell with DP
		assertThat(b.total()).isEqualByComparingTo("6.33"); // an intraday buy
		assertThat(b.adjustments()).singleElement().satisfies(a -> {
			assertThat(a.getQuantity()).isEqualTo(10);
			assertThat(a.getDpCharge()).isEqualByComparingTo("-15.34");
			assertThat(a.getStt()).isEqualByComparingTo("-11.47"); // 15.30 delivery -> 3.83 intraday
			assertThat(a.getTotal()).isEqualByComparingTo("-21.40"); // 31.22 -> 9.82
			assertThat(a.getNote()).contains("DP given back");
		});
	}

	@Test
	void partOfASellMeetsTheDaysBuysAndTheRestIsDelivered() {
		buy(10, "1000");
		Recorded first = sell(4, "1010"); // 4 of the 10 bought today
		Recorded second = sell(10, "1010"); // the other 6, and 4 from the demat

		assertThat(fills.get(1).getIntradayQuantity()).isEqualTo(4);
		assertThat(fills.get(1).getDpCharge()).isEqualByComparingTo("0"); // nothing left the demat
		assertThat(first.adjustments()).singleElement().satisfies(a -> assertThat(a.getQuantity()).isEqualTo(4));

		assertThat(fills.get(2).getIntradayQuantity()).isEqualTo(6);
		assertThat(fills.get(2).getDpCharge()).isEqualByComparingTo("15.34"); // 4 shares left the demat
		assertThat(second.adjustments()).singleElement().satisfies(a -> {
			assertThat(a.getOrderId()).isEqualTo(fills.get(0).getOrderId());
			assertThat(a.getQuantity()).isEqualTo(6);
		});
	}

	@Test
	void theDpComesBackOnlyWhenEverySellIsMet() {
		sell(10, "1500");
		Recorded half = buy(5, "1490");
		Recorded rest = buy(5, "1490");

		assertThat(half.adjustments()).singleElement().satisfies(a -> {
			assertThat(a.getQuantity()).isEqualTo(5);
			assertThat(a.getDpCharge()).isEqualByComparingTo("0"); // 5 still leave the demat
		});
		assertThat(rest.adjustments()).singleElement().satisfies(a -> {
			assertThat(a.getQuantity()).isEqualTo(5);
			assertThat(a.getDpCharge()).isEqualByComparingTo("-15.34"); // in the same correction
		});

		sell(3, "1500"); // shares leave the demat again: DP again
		assertThat(fills.get(3).getDpCharge()).isEqualByComparingTo("15.34");
	}

	@Test
	void earlierFillsAreMetOldestFirst() {
		buy(3, "1000");
		buy(5, "1001");
		Recorded s = sell(6, "1010");

		assertThat(s.adjustments()).extracting(ChargeAdjustment::getOrderId, ChargeAdjustment::getQuantity)
				.containsExactly(org.assertj.core.groups.Tuple.tuple(fills.get(0).getOrderId(), 3),
						org.assertj.core.groups.Tuple.tuple(fills.get(1).getOrderId(), 3));
		Recorded more = sell(4, "1010");
		assertThat(more.adjustments()).singleElement().satisfies(a -> {
			assertThat(a.getOrderId()).isEqualTo(fills.get(1).getOrderId());
			assertThat(a.getQuantity()).isEqualTo(2); // what was left of the second buy
		});
		assertThat(fills.get(3).getIntradayQuantity()).isEqualTo(2);
	}

	@Test
	void anotherDayOrScripOrIntradayProductIsNotNetted() {
		buy(10, "1000");
		service.record(filled("PAPER", "NSE:TCS", Product.CNC, OrderSide.SELL, 10, "1000"));
		service.record(filled("PAPER", "NSE:INFY", Product.MIS, OrderSide.SELL, 10, "1000"));
		clock.advance(Duration.ofDays(1));
		sell(10, "1000");

		assertThat(adjustments).isEmpty();
		assertThat(fills).allMatch(f -> f.getIntradayQuantity() == 0);
	}

	@Test
	void anUnrecordedEarlierFillGetsAnUnrecordedCorrection() {
		BrokerOrder unpriced = filled("PAPER", "NSE:INFY", Product.CNC, OrderSide.BUY, 10, "1000");
		when(rates.findByBrokerCodeAndSegmentAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(eq("ZERODHA"),
				eq(Segment.EQ_DELIVERY), any())).thenReturn(List.of());
		service.record(unpriced); // no delivery rates then: not recorded
		when(rates.findByBrokerCodeAndSegmentAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(eq("ZERODHA"),
				eq(Segment.EQ_DELIVERY), any())).thenReturn(Rates.delivery());

		Recorded s = sell(10, "1010");

		assertThat(s.total()).isNotNull(); // all of it intraday: intraday rates price it
		assertThat(s.adjustments()).singleElement().satisfies(a -> {
			assertThat(a.isRecorded()).isFalse();
			assertThat(a.getTotal()).isNull();
			assertThat(a.getQuantity()).isEqualTo(10);
		});
	}
}
