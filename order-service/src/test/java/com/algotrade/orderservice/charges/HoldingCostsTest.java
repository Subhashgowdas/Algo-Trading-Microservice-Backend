package com.algotrade.orderservice.charges;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.charges.HoldingCost.Kind;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.trading.TradePlan;

/** What holding shares bought with MTF costs: a day's interest on what the broker funds, and pledging. */
class HoldingCostsTest {

	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final LocalDate BOUGHT = LocalDate.of(2026, 12, 23); // a Wednesday

	private final MutableClock clock = new MutableClock(at(BOUGHT, "10:30"), IST);
	private final ChargeRateRepository rates = mock(ChargeRateRepository.class);
	private final HoldingCostRepository repository = mock(HoldingCostRepository.class);
	private final List<HoldingCost> kept = new ArrayList<>();
	private final HoldingCosts costs = new HoldingCosts(repository, new MtfRates(new ChargeRateBook(rates, clock)),
			TestBrokers.registry(TestBrokers.paper("ZERODHA")), new TradingProperties(IST), clock);
	private final TradePlan plan = mock(TradePlan.class);

	private static Instant at(LocalDate day, String time) {
		return day.atTime(java.time.LocalTime.parse(time)).atZone(IST).toInstant();
	}

	@BeforeEach
	void tenSharesAt1500WithATenThousandLoan() {
		when(rates.findAll()).thenReturn(Rates.mtf());
		when(repository.findByPlanIdOrderById(anyLong())).thenAnswer(call -> List.copyOf(kept));
		when(repository.saveAll(any())).thenAnswer(call -> {
			List<HoldingCost> made = call.getArgument(0);
			kept.addAll(made);
			return made;
		});
		when(plan.getId()).thenReturn(5L);
		when(plan.getUserId()).thenReturn(7L);
		when(plan.getBrokerCode()).thenReturn("PAPER"); // charged at its feed's rates
		when(plan.getInstrument()).thenReturn("NSE:INFY");
		when(plan.getProduct()).thenReturn(Product.MTF);
		when(plan.getQuantity()).thenReturn(10);
		when(plan.units()).thenReturn(BigDecimal.ONE);
		when(plan.getEntryFillPrice()).thenReturn(new BigDecimal("1500"));
		when(plan.getEntryFilledAt()).thenReturn(at(BOUGHT, "10:30"));
		when(plan.getBlockedAmount()).thenReturn(new BigDecimal("5000"));
	}

	@Test
	void nothingIsOwedOnTheDayOfTheBuyNorForSharesSoldThatDay() {
		assertThat(costs.recordDue(plan)).isEmpty();

		when(plan.getClosedAt()).thenReturn(at(BOUGHT, "15:00"));
		clock.setInstant(at(BOUGHT.plusDays(3), "10:00"));
		assertThat(costs.recordDue(plan)).isEmpty();
	}

	@Test
	void eachDayIsChargedOnceAndDaysMissedAreMadeUp() {
		clock.setInstant(at(BOUGHT.plusDays(1), "01:02"));
		assertThat(costs.recordDue(plan)).extracting(HoldingCost::getKind).containsExactly(Kind.PLEDGE, Kind.INTEREST);
		assertThat(costs.recordDue(plan)).as("the next hour").isEmpty();

		clock.setInstant(at(BOUGHT.plusDays(4), "09:02")); // the service was down since Thursday; the weekend counts
		List<HoldingCost> made = costs.recordDue(plan);

		assertThat(made).extracting(HoldingCost::getKind).containsOnly(Kind.INTEREST);
		assertThat(made).extracting(HoldingCost::getDay).containsExactly(BOUGHT.plusDays(2), BOUGHT.plusDays(3),
				BOUGHT.plusDays(4));
		assertThat(made).allSatisfy(c -> assertThat(c.getInterest()).isEqualByComparingTo("4.00")); // 0.04% of ₹10,000
		assertThat(kept.getFirst().getTotal()).isEqualByComparingTo("17.70"); // ₹15 and 18% GST
		assertThat(kept.getFirst().getPledge()).isEqualByComparingTo("15.00");
	}

	@Test
	void theSaleEndsTheInterestAndUnpledges() {
		when(plan.getClosedAt()).thenReturn(at(BOUGHT.plusDays(1), "11:00"));
		clock.setInstant(at(BOUGHT.plusDays(6), "09:02"));

		assertThat(costs.recordDue(plan)).extracting(HoldingCost::getKind)
				.containsExactly(Kind.PLEDGE, Kind.INTEREST, Kind.UNPLEDGE);
	}

	@Test
	void aCostWithoutARateIsKeptAsNotKnown() {
		when(rates.findAll()).thenReturn(List.of());
		HoldingCosts none = new HoldingCosts(repository, new MtfRates(new ChargeRateBook(rates, clock)),
				TestBrokers.registry(TestBrokers.paper("ZERODHA")), new TradingProperties(IST), clock);
		clock.setInstant(at(BOUGHT.plusDays(1), "09:02"));

		assertThat(none.recordDue(plan)).allSatisfy(c -> assertThat(c.getTotal()).isNull());
	}

	@Test
	void sharesBoughtInFullOweNoInterest() {
		when(plan.getBlockedAmount()).thenReturn(new BigDecimal("15000"));
		clock.setInstant(at(BOUGHT.plusDays(1), "09:02"));

		assertThat(costs.recordDue(plan)).extracting(HoldingCost::getKind).containsExactly(Kind.PLEDGE);
	}

	@Test
	void otherProductsOweNothing() {
		when(plan.getProduct()).thenReturn(Product.CNC);
		clock.setInstant(at(BOUGHT.plusDays(5), "09:02"));

		assertThat(costs.recordDue(plan)).isEmpty();
	}
}
