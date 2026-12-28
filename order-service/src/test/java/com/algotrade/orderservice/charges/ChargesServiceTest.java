package com.algotrade.orderservice.charges;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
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

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.charges.ChargesService.Recorded;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.trading.BrokerOrder;
import com.algotrade.orderservice.trading.InstrumentSnapshot;
import com.algotrade.orderservice.trading.SettlementType;
import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.OrderSide;

/** The charges engine over in-memory tables: segments, rates, DP, and same-day delivery netting. */
class ChargesServiceTest {

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final ChargeRateRepository rates = mock(ChargeRateRepository.class);
	private final List<ChargeRate> table = new ArrayList<>();
	private final ChargeRateBook book = new ChargeRateBook(rates, clock);
	private final FillChargeRepository fillRepo = mock(FillChargeRepository.class);
	private final ChargeAdjustmentRepository adjustmentRepo = mock(ChargeAdjustmentRepository.class);
	private final ExpirySettlementRepository settlementRepo = mock(ExpirySettlementRepository.class);
	private final HoldingCostRepository holdingRepo = mock(HoldingCostRepository.class);
	private final BrokerRegistry brokers = TestBrokers.registry(TestBrokers.paper("ZERODHA"));
	private final List<FillCharge> fills = new ArrayList<>();
	private final List<ChargeAdjustment> adjustments = new ArrayList<>();
	private final AtomicLong ids = new AtomicLong();
	private ChargesService service;

	@BeforeEach
	void setUp() {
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
		table.addAll(Rates.intraday());
		table.addAll(Rates.delivery());
		table.addAll(Rates.options());
		when(rates.findAll()).thenAnswer(call -> List.copyOf(table));
		service = service(brokers);
	}

	ChargesService service(BrokerRegistry brokers) {
		return new ChargesService(book, fillRepo, adjustmentRepo, settlementRepo,
				new HoldingCosts(holdingRepo, new MtfRates(book), brokers,
						new TradingProperties(ZoneId.of("Asia/Kolkata")), clock), brokers,
				new TradingProperties(ZoneId.of("Asia/Kolkata")), clock);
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
		service = service(TestBrokers.registry(TestBrokers.paper(null)));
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
		table.removeIf(r -> r.getSegment() == Segment.EQ_DELIVERY);
		book.changed();
		service.record(unpriced); // no delivery rates then: not recorded
		table.addAll(Rates.delivery());
		book.changed();

		Recorded s = sell(10, "1010");

		assertThat(s.total()).isNotNull(); // all of it intraday: intraday rates price it
		assertThat(s.adjustments()).singleElement().satisfies(a -> {
			assertThat(a.isRecorded()).isFalse();
			assertThat(a.getTotal()).isNull();
			assertThat(a.getQuantity()).isEqualTo(10);
		});
	}

	// ---------------------------------------------------------------- settled at expiry

	private final List<ExpirySettlement> settled = new ArrayList<>();

	/** An open plan of 75 on {@code instrument}, filled at {@code entry}. */
	private TradePlan openPlan(String instrument, com.algotrade.orderservice.discipline.Side side, String entry) {
		when(settlementRepo.findByPlanId(anyLong())).thenAnswer(call -> settled.stream()
				.filter(e -> e.getPlanId() == (long) call.getArgument(0)).findFirst());
		when(settlementRepo.save(any(ExpirySettlement.class))).thenAnswer(call -> saved(settled, call.getArgument(0)));
		TradePlan plan = TradePlan.decided(7, new PlanRequest("PAPER", instrument, side, EntryType.MARKET, null,
				new BigDecimal("1"), new BigDecimal("1000000"), 75), new Decision(true, 75, new BigDecimal(entry),
						BigDecimal.ONE, List.of()), clock.instant());
		ReflectionTestUtils.setField(plan, "id", ids.incrementAndGet());
		plan.entryFilled(new BigDecimal(entry), clock.instant());
		return plan;
	}

	static final java.time.LocalDate EXPIRY = java.time.LocalDate.parse("2026-12-23");
	static final java.time.Instant TAKEN = java.time.Instant.parse("2026-12-20T04:00:00Z");

	/** A NIFTY option as the plan kept it: cash-settled on the index. */
	private static InstrumentSnapshot option(String strike, String type) {
		return new InstrumentSnapshot("ZERODHA", TAKEN, "NIFTY", type, EXPIRY, new BigDecimal(strike), 75, SettlementType.CASH,
				"NSE:NIFTY 50");
	}

	private static InstrumentSnapshot future(String underlying, SettlementType type, String spot) {
		return new InstrumentSnapshot("ZERODHA", TAKEN, underlying, "FUT", EXPIRY, null, 75, type, spot);
	}

	private static SettlementPrice close(String spot, String price) {
		return new SettlementPrice(spot, new BigDecimal(price), true, "Kite day close of " + spot + " on 2026-12-23");
	}

	private static SettlementPrice typed(String price) {
		return SettlementPrice.typed(new BigDecimal(price));
	}

	private void exerciseRates() {
		table.add(Rates.rate(Segment.OPT_EXERCISE, "*", ChargeRate.Component.STT, ChargeRate.Side.BUY, "0.15", "0", null,
				false, Rates.FROM));
		book.changed();
	}

	@Test
	void anIndexOptionBoughtAndExercisedPaysSttOnItsIntrinsicValue() {
		exerciseRates();
		TradePlan plan = openPlan("NFO:NIFTY26D2324100CE", com.algotrade.orderservice.discipline.Side.LONG, "100");

		ChargesService.Settled s = service.settle(plan, option("24100", "CE"), close("NSE:NIFTY 50", "24187.35"),
				SettlementType.CASH, new BigDecimal("87.35"), new BigDecimal("-948.75"), false);

		assertThat(s.outcome()).isEqualTo(ExpirySettlement.Outcome.EXERCISED);
		assertThat(s.total()).isEqualByComparingTo("9.83"); // 0.15% of 87.35 x 75 = 6,551.25
		assertThat(settled).singleElement().satisfies(e -> {
			assertThat(e.isRecorded()).isTrue();
			assertThat(e.getTurnover()).isEqualByComparingTo("6551.25");
			assertThat(e.getStt()).isEqualByComparingTo("9.83");
			assertThat(e.getRatesBroker()).isEqualTo("ZERODHA"); // paper is charged as its feed would be
			assertThat(e.getSpot()).isEqualTo("NSE:NIFTY 50");
			assertThat(e.getSettlePrice()).isEqualByComparingTo("24187.35");
		});
	}

	@Test
	void theAuditKeepsTheSnapshotThePriceAndWhereItCameFrom() {
		TradePlan plan = openPlan("NFO:NIFTY26D2324100CE", com.algotrade.orderservice.discipline.Side.LONG, "100");

		service.settle(plan, option("24100", "CE"), close("NSE:NIFTY 50", "24187.35"), SettlementType.CASH,
				new BigDecimal("87.35"), new BigDecimal("-948.75"), false);

		assertThat(settled).singleElement().satisfies(e -> {
			assertThat(e.getUnderlying()).isEqualTo("NIFTY");
			assertThat(e.getInstrumentType()).isEqualTo("CE");
			assertThat(e.getExpiry()).isEqualTo(EXPIRY);
			assertThat(e.getStrike()).isEqualByComparingTo("24100");
			assertThat(e.getSettlementType()).isEqualTo(SettlementType.CASH);
			assertThat(e.getSnapshotBroker()).isEqualTo("ZERODHA");
			assertThat(e.getSnapshotAt()).isEqualTo(TAKEN);
			assertThat(e.isVerified()).isTrue();
			assertThat(e.getPriceSource()).isEqualTo("Kite day close of NSE:NIFTY 50 on 2026-12-23");
			assertThat(e.getEntryPrice()).isEqualByComparingTo("100");
			assertThat(e.getValue()).isEqualByComparingTo("87.35");
			assertThat(e.getRealizedPnl()).isEqualByComparingTo("-948.75");
		});
		assertThat(ExpirySettlementView.of(settled.get(0)).priceSource()).contains("Kite day close");
	}

	@Test
	void aSettlementIsChargedOnce() {
		exerciseRates();
		TradePlan plan = openPlan("NFO:NIFTY26D2324100CE", com.algotrade.orderservice.discipline.Side.LONG, "100");
		service.settle(plan, option("24100", "CE"), typed("24187.35"), SettlementType.CASH, new BigDecimal("87.35"),
				new BigDecimal("-948.75"), true);

		ChargesService.Settled again = service.settle(plan, option("24100", "CE"), typed("24187.35"), SettlementType.CASH,
				new BigDecimal("87.35"), new BigDecimal("-948.75"), true);

		assertThat(again.total()).isEqualByComparingTo("9.83");
		assertThat(settled).hasSize(1);
		assertThat(settled.get(0).isManual()).isTrue();
		assertThat(settled.get(0).isVerified()).isFalse();
		assertThat(settled.get(0).getSpot()).isNull();
		assertThat(settled.get(0).getPriceSource()).isEqualTo("typed by the trader");
	}

	@Test
	void worthlessAssignedAndCashSettledFuturesPayNothingMore() {
		exerciseRates();
		var worthless = service.settle(openPlan("NFO:NIFTY26D2324300CE", com.algotrade.orderservice.discipline.Side.LONG, "40"),
				option("24300", "CE"), close("NSE:NIFTY 50", "24187.35"), SettlementType.CASH, BigDecimal.ZERO,
				new BigDecimal("-3000"), false);
		var assigned = service.settle(openPlan("NFO:NIFTY26D2324100CE", com.algotrade.orderservice.discipline.Side.SHORT, "100"),
				option("24100", "CE"), close("NSE:NIFTY 50", "24187.35"), SettlementType.CASH, new BigDecimal("87.35"),
				new BigDecimal("948.75"), false);
		var future = service.settle(openPlan("NFO:NIFTY26DECFUT", com.algotrade.orderservice.discipline.Side.LONG, "24000"),
				future("NIFTY", SettlementType.CASH, "NSE:NIFTY 50"), close("NSE:NIFTY 50", "24187.35"), SettlementType.CASH,
				new BigDecimal("24187.35"), new BigDecimal("14051.25"), false);

		assertThat(List.of(worthless.outcome(), assigned.outcome(), future.outcome())).containsExactly(
				ExpirySettlement.Outcome.WORTHLESS, ExpirySettlement.Outcome.ASSIGNED, ExpirySettlement.Outcome.SETTLED);
		assertThat(List.of(worthless.total(), assigned.total(), future.total()))
				.allSatisfy(t -> assertThat(t).isEqualByComparingTo("0"));
		assertThat(settled).allMatch(ExpirySettlement::isRecorded);
	}

	@Test
	void sharesDeliveredAndCommoditySettlementsAreNotGuessed() {
		var delivered = service.settle(openPlan("NFO:INFY26DEC1500CE", com.algotrade.orderservice.discipline.Side.LONG, "20"),
				new InstrumentSnapshot("ZERODHA", TAKEN, "INFY", "CE", EXPIRY, new BigDecimal("1500"), 400,
						SettlementType.PHYSICAL, "NSE:INFY"),
				close("NSE:INFY", "1512.40"), SettlementType.PHYSICAL, new BigDecimal("12.40"), new BigDecimal("-570"), false);
		var crude = service.settle(openPlan("MCX:CRUDEOIL26DECFUT", com.algotrade.orderservice.discipline.Side.LONG, "6000"),
				future("CRUDEOIL", null, null), typed("6100"), null, new BigDecimal("6100"), new BigDecimal("7500"), true);

		assertThat(delivered.outcome()).isEqualTo(ExpirySettlement.Outcome.DELIVERED);
		assertThat(delivered.total()).isNull();
		assertThat(delivered.note()).contains("delivery charges");
		assertThat(crude.outcome()).isEqualTo(ExpirySettlement.Outcome.SETTLED);
		assertThat(crude.total()).isNull();
		assertThat(crude.note()).contains("MCX");
		assertThat(settled.get(1).getSettlementType()).isNull();
	}

	@Test
	void deliveriesSayWhichWayTheSharesWentAndAtWhatPrice() {
		var long_ = com.algotrade.orderservice.discipline.Side.LONG;
		var short_ = com.algotrade.orderservice.discipline.Side.SHORT;
		when(settlementRepo.findByUserIdAndOutcomeOrderByIdDesc(7L, ExpirySettlement.Outcome.DELIVERED)).thenAnswer(call -> settled);
		deliver("NFO:INFY26DEC1500CE", long_, "CE");
		deliver("NFO:INFY26DEC1500CE", short_, "CE");
		deliver("NFO:INFY26DEC1500PE", long_, "PE");
		deliver("NFO:INFY26DEC1500PE", short_, "PE");
		deliver("NFO:INFY26DECFUT", long_, "FUT");

		assertThat(service.deliveries(7)).extracting(DeliveryView::received).containsExactly(true, false, false, true, true);
		DeliveryView option = service.deliveries(7).getFirst();
		assertThat(option.underlying()).isEqualTo("INFY");
		assertThat(option.price()).isEqualByComparingTo("1500");
		assertThat(option.value()).isEqualByComparingTo(option.shares().multiply(new BigDecimal("1500")));
		assertThat(service.deliveries(7).getLast().price()).isEqualByComparingTo("1512.40");
	}

	private void deliver(String contract, com.algotrade.orderservice.discipline.Side side, String type) {
		service.settle(openPlan(contract, side, "20"), new InstrumentSnapshot("ZERODHA", TAKEN, "INFY", type, EXPIRY,
				new BigDecimal("1500"), 400, SettlementType.PHYSICAL, "NSE:INFY"), close("NSE:INFY", "1512.40"),
				SettlementType.PHYSICAL, new BigDecimal("12.40"), BigDecimal.ZERO, false);
	}

	@Test
	void anExerciseNoRateCoversIsNotRecorded() {
		var s = service.settle(openPlan("NFO:NIFTY26D2324100CE", com.algotrade.orderservice.discipline.Side.LONG, "100"),
				option("24100", "CE"), close("NSE:NIFTY 50", "24187.35"), SettlementType.CASH, new BigDecimal("87.35"),
				new BigDecimal("-948.75"), false);

		assertThat(s.outcome()).isEqualTo(ExpirySettlement.Outcome.EXERCISED);
		assertThat(s.total()).isNull();
		assertThat(s.note()).contains("OPT_EXERCISE");
	}
}
