package com.algotrade.orderservice.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.charges.ChargeAdjustmentRepository;
import com.algotrade.orderservice.charges.ChargesCalculator.Breakdown;
import com.algotrade.orderservice.charges.ExpirySettlementRepository;
import com.algotrade.orderservice.charges.FillCharge;
import com.algotrade.orderservice.charges.FillChargeRepository;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradePlanRepository;
import com.algotrade.orderservice.trading.TradingException;

/** The figures of the daily and weekly audit: before and after charges and taxes, their shares, and the change. */
class TradeAuditsTest {

	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final LocalDate MONDAY = LocalDate.of(2026, 12, 21);
	private static final LocalDate FRIDAY = LocalDate.of(2026, 12, 18);

	private final TradePlanRepository plans = mock(TradePlanRepository.class);
	private final FillChargeRepository fills = mock(FillChargeRepository.class);
	private final TradeAudits audits = new TradeAudits(new TradeResults(plans, fills,
			mock(ChargeAdjustmentRepository.class), mock(ExpirySettlementRepository.class),
			mock(com.algotrade.orderservice.charges.HoldingCostRepository.class), new TradingProperties(IST)), plans,
			Clock.fixed(Instant.parse("2026-12-21T12:00:00Z"), IST));

	@BeforeEach
	void aMondayAfterAFriday() {
		List<TradePlan> monday = List.of(plan("NSE:INFY", "100", 10, "600"), plan("NSE:TCS", "200", 10, "400"),
				plan("NSE:INFY", "100", 20, "-300"), plan("NSE:SBIN", "50", 20, "0"));
		List<FillCharge> mondayFills = List.of(charge(7, "NSE:INFY", "20", "30"), charge(7, "NSE:TCS", "10", "40"),
				charge(7, "NSE:HDFC", "0", "10"), charge(7, "NSE:SBIN", null, null), charge(8, "NSE:TCS", "1", "1"));
		List<TradePlan> friday = List.of(plan("NSE:INFY", "100", 10, "-200"));
		closedOn(MONDAY, monday);
		closedOn(FRIDAY, friday);
		when(fills.findByFilledAtGreaterThanEqualAndFilledAtLessThanOrderById(start(MONDAY), start(MONDAY.plusDays(1))))
				.thenReturn(mondayFills);
		TradePlan last = plan("NSE:INFY", "100", 10, "-200");
		ReflectionTestUtils.setField(last, "closedAt", Instant.parse("2026-12-18T09:00:00Z"));
		when(plans.findFirstByUserIdAndStatusAndClosedAtLessThanOrderByClosedAtDesc(7, PlanStatus.CLOSED, start(MONDAY)))
				.thenReturn(Optional.of(last));
		when(plans.countByUserIdAndStatusAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(eq(7L), eq(PlanStatus.REJECTED),
				any(), any())).thenReturn(3);
	}

	@Test
	void aDaysTradesBeforeAndAfterChargesAndTaxes() {
		TradeAudit audit = paper(MONDAY, MONDAY);
		Totals t = audit.totals();

		assertThat(audit.mode()).isEqualTo(TradingMode.PAPER);
		assertThat(audit.refusedEntries()).isEqualTo(3);
		assertThat(List.of(t.trades(), t.wins(), t.losses(), t.fills())).containsExactly(4, 2, 1, 4);
		assertThat(t.successPercent()).isEqualByComparingTo("50");
		assertThat(t.won()).isEqualByComparingTo("1000");
		assertThat(t.lost()).isEqualByComparingTo("300");
		assertThat(t.grossPnl()).isEqualByComparingTo("700");
		assertThat(t.costs().fees()).isEqualByComparingTo("30");
		assertThat(t.costs().taxes()).isEqualByComparingTo("80");
		assertThat(t.costs().total()).isEqualByComparingTo("110");
		assertThat(t.costs().notRecorded()).isEqualTo(1);
		assertThat(t.costs().complete()).isNull();
		assertThat(t.netPnl()).isEqualByComparingTo("590");
		assertThat(t.invested()).isEqualByComparingTo("6000"); // 1,000 + 2,000 + 2,000 + 1,000
		assertThat(t.returnBeforePercent()).isEqualByComparingTo("11.67");
		assertThat(t.returnAfterPercent()).isEqualByComparingTo("9.83");
	}

	@Test
	void whereEveryHundredWonWent() {
		Totals.Shares shares = paper(MONDAY, MONDAY).totals().ofWinnings();

		assertThat(shares.lossesPercent()).isEqualByComparingTo("30");
		assertThat(shares.feesPercent()).isEqualByComparingTo("3");
		assertThat(shares.taxesPercent()).isEqualByComparingTo("8");
		assertThat(shares.keptPercent()).isEqualByComparingTo("59");
	}

	@Test
	void aMondayIsComparedWithTheLastDayTradedNotSunday() {
		TradeAudit.Comparison before = paper(MONDAY, MONDAY).compared();

		assertThat(before.from()).isEqualTo(FRIDAY);
		assertThat(before.to()).isEqualTo(FRIDAY);
		assertThat(before.netChange()).isEqualByComparingTo("790"); // from -200 to 590
		assertThat(before.netChangePercent()).isEqualByComparingTo("395"); // of the size of the loss: a rise
	}

	@Test
	void aWeekIsComparedWithTheSevenDaysBefore() {
		LocalDate from = LocalDate.of(2026, 12, 20);
		LocalDate to = LocalDate.of(2026, 12, 26);
		when(plans.findByStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(PlanStatus.CLOSED, start(from),
				start(to.plusDays(1)))).thenReturn(List.of(plan("NSE:INFY", "100", 10, "50")));
		when(plans.findByStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(PlanStatus.CLOSED,
				start(LocalDate.of(2026, 12, 13)), start(from))).thenReturn(List.of(plan("NSE:INFY", "100", 10, "100")));

		TradeAudit.Comparison before = paper(from, to).compared();

		assertThat(before.from()).isEqualTo(LocalDate.of(2026, 12, 13));
		assertThat(before.to()).isEqualTo(LocalDate.of(2026, 12, 19));
		assertThat(before.netChangePercent()).isEqualByComparingTo("-50");
	}

	@Test
	void eachStockTradedBestFirstAndTheLosingTrades() {
		TradeAudit audit = paper(MONDAY, MONDAY);

		assertThat(audit.instruments()).extracting(TradeAudit.InstrumentResult::instrument)
				.containsExactly("NSE:TCS", "NSE:INFY", "NSE:SBIN", "NSE:HDFC");
		TradeAudit.InstrumentResult infy = audit.instruments().get(1);
		assertThat(List.of(infy.trades(), infy.wins(), infy.losses())).containsExactly(2, 1, 1);
		assertThat(infy.netPnl()).isEqualByComparingTo("250");
		assertThat(audit.instruments().getLast().trades()).isZero(); // bought, still open: only its charges
		assertThat(audit.losingTrades()).singleElement().satisfies(l -> {
			assertThat(l.instrument()).isEqualTo("NSE:INFY");
			assertThat(l.realizedPnl()).isEqualByComparingTo("-300");
		});
	}

	@Test
	void withoutAWinOrAnythingBeforeThereIsNoPercentageMadeUp() {
		when(plans.findFirstByUserIdAndStatusAndClosedAtLessThanOrderByClosedAtDesc(anyLong(), any(), any()))
				.thenReturn(Optional.empty());

		TradeAudit nothing = paper(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 1));

		assertThat(nothing.totals().trades()).isZero();
		assertThat(nothing.totals().successPercent()).isNull();
		assertThat(nothing.totals().returnAfterPercent()).isNull();
		assertThat(nothing.totals().ofWinnings()).isNull();
		assertThat(nothing.compared()).isNull();
	}

	@Test
	void everyoneWhoTradedOrPaidHasAnAuditAndTheRangeIsBounded() {
		assertThat(ModeContext.call(TradingMode.PAPER, () -> audits.all(MONDAY, MONDAY)))
				.extracting(TradeAudit::userId).containsExactly(7L, 8L);
		assertThatThrownBy(() -> paper(MONDAY, FRIDAY)).isInstanceOf(TradingException.class);
		assertThatThrownBy(() -> paper(MONDAY.minusDays(366), MONDAY)).isInstanceOf(TradingException.class);
	}

	private TradeAudit paper(LocalDate from, LocalDate to) {
		return ModeContext.call(TradingMode.PAPER, () -> audits.of(7, from, to));
	}

	private void closedOn(LocalDate day, List<TradePlan> closed) {
		when(plans.findByStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(PlanStatus.CLOSED, start(day),
				start(day.plusDays(1)))).thenReturn(closed);
	}

	private static Instant start(LocalDate day) {
		return day.atStartOfDay(IST).toInstant();
	}

	private static TradePlan plan(String instrument, String entry, int quantity, String pnl) {
		TradePlan p = BeanUtils.instantiateClass(TradePlan.class);
		ReflectionTestUtils.setField(p, "id", 1L);
		ReflectionTestUtils.setField(p, "userId", 7L);
		ReflectionTestUtils.setField(p, "brokerCode", "PAPER");
		ReflectionTestUtils.setField(p, "instrument", instrument);
		ReflectionTestUtils.setField(p, "entryFillPrice", new BigDecimal(entry));
		ReflectionTestUtils.setField(p, "quantity", quantity);
		ReflectionTestUtils.setField(p, "realizedPnl", new BigDecimal(pnl));
		return p;
	}

	/** Brokerage {@code fees} and STT {@code taxes}; null: not recorded. */
	private static FillCharge charge(long user, String instrument, String fees, String taxes) {
		FillCharge c = mock(FillCharge.class);
		when(c.getUserId()).thenReturn(user);
		when(c.getInstrument()).thenReturn(instrument);
		if (fees != null) {
			BigDecimal zero = BigDecimal.ZERO;
			BigDecimal fee = new BigDecimal(fees);
			BigDecimal tax = new BigDecimal(taxes);
			when(c.getTotal()).thenReturn(fee.add(tax));
			when(c.breakdown()).thenReturn(new Breakdown(zero, fee, tax, zero, zero, zero, zero, zero, zero, fee.add(tax),
					List.of()));
			when(c.getPledge()).thenReturn(zero);
			when(c.getInterest()).thenReturn(zero);
		}
		return c;
	}
}
