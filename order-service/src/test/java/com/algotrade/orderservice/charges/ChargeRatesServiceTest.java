package com.algotrade.orderservice.charges;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.charges.ChargeRate.Component;
import com.algotrade.orderservice.charges.ChargeRate.Side;
import com.algotrade.orderservice.charges.ChargeRatesService.RateRequest;
import com.algotrade.orderservice.charges.ChargeRatesService.RateView;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.TradingException;

class ChargeRatesServiceTest {

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final ChargeRateRepository repo = mock(ChargeRateRepository.class);
	private final List<ChargeRate> table = new ArrayList<>();
	private final ChargeRateBook book = new ChargeRateBook(repo, clock);
	private final ChargeRatesService service = new ChargeRatesService(repo, book, clock);

	@BeforeEach
	void setUp() {
		when(repo.save(any(ChargeRate.class))).thenAnswer(call -> {
			ChargeRate r = call.getArgument(0);
			ReflectionTestUtils.setField(r, "id", (long) table.size() + 1);
			table.add(r);
			return r;
		});
		when(repo.findAll()).thenAnswer(call -> List.copyOf(table));
		when(repo.findByBrokerCodeOrderByEffectiveFromDescIdDesc(anyString())).thenAnswer(call -> table.stream()
				.filter(r -> r.getBrokerCode().equals(call.getArgument(0)))
				.sorted(Comparator.comparing(ChargeRate::getEffectiveFrom).thenComparing(ChargeRate::getId)
						.reversed())
				.toList());
	}

	private static RateRequest stt(String percent, Instant from) {
		return new RateRequest("zerodha", Segment.EQ_INTRADAY, null, Component.STT, Side.SELL, new BigDecimal(percent),
				null, null, null, from, "budget change");
	}

	private static String code(Throwable t) {
		return ((TradingException) t).getCode();
	}

	@Test
	void aRateStartsNowOrLaterNeverBefore() {
		assertThatThrownBy(() -> service.add(1, stt("0.03", clock.instant().minus(Duration.ofHours(1)))))
				.isInstanceOf(TradingException.class).satisfies(t -> assertThat(code(t)).isEqualTo("RATE_BACKDATED"));
		assertThatThrownBy(() -> service.add(1, stt("0.03", clock.instant().plus(Duration.ofDays(400)))))
				.satisfies(t -> assertThat(code(t)).isEqualTo("RATE_INVALID"));
	}

	@Test
	void aLaterRateTakesOverOnlyFromItsDate() {
		RateView now = service.add(1, stt("0.025", null));
		RateView later = service.add(1, stt("0.03", clock.instant().plus(Duration.ofDays(10))));

		assertThat(now.inForce()).isTrue();
		assertThat(now.exchange()).isEqualTo("*");
		assertThat(now.brokerCode()).isEqualTo("ZERODHA");
		assertThat(now.taxable()).isFalse(); // STT carries no GST
		assertThat(later.inForce()).isFalse();

		clock.advance(Duration.ofDays(11));
		List<RateView> list = service.list("ZERODHA");
		assertThat(list).extracting(RateView::percent, RateView::inForce)
				.containsExactly(org.assertj.core.groups.Tuple.tuple(new BigDecimal("0.03"), true),
						org.assertj.core.groups.Tuple.tuple(new BigDecimal("0.025"), false));
	}

	@Test
	void anAddedRateIsChargedAtOnceAndALaterOneFromItsDate() {
		assertThat(book.inForce("ZERODHA", Segment.EQ_INTRADAY, clock.instant(), OrderSide.SELL, "NSE")).isEmpty();

		service.add(1, stt("0.025", null));
		service.add(1, stt("0.03", clock.instant().plus(Duration.ofDays(10))));

		assertThat(book.inForce("ZERODHA", Segment.EQ_INTRADAY, clock.instant(), OrderSide.SELL, "NSE"))
				.extractingByKey(Component.STT).extracting(ChargeRate::getPercent).isEqualTo(new BigDecimal("0.025"));
		assertThat(book.inForce("ZERODHA", Segment.EQ_INTRADAY, clock.instant(), OrderSide.BUY, "NSE")).isEmpty();
		assertThat(book.inForce("ZERODHA", Segment.EQ_INTRADAY, clock.instant().plus(Duration.ofDays(11)), OrderSide.SELL,
				"NSE")).extractingByKey(Component.STT).extracting(ChargeRate::getPercent).isEqualTo(new BigDecimal("0.03"));
	}

	@Test
	void brokerageIsTaxableByDefault() {
		RateView v = service.add(1, new RateRequest("ZERODHA", Segment.OPT, "nfo", Component.BROKERAGE, Side.BOTH, null,
				new BigDecimal("20"), null, null, null, null));

		assertThat(v.taxable()).isTrue();
		assertThat(v.exchange()).isEqualTo("NFO");
		assertThat(v.percent()).isEqualByComparingTo("0");
	}

	@Test
	void paperHasNoRatesOfItsOwn() {
		assertThatThrownBy(() -> service.add(1, new RateRequest("PAPER", Segment.OPT, null, Component.BROKERAGE,
				Side.BOTH, null, BigDecimal.ONE, null, null, null, null)))
				.satisfies(t -> assertThat(code(t)).isEqualTo("RATE_INVALID"));
	}

	@Test
	void badValuesAreRefused() {
		assertThatThrownBy(() -> service.add(1, stt("-1", null))).satisfies(t -> assertThat(code(t)).isEqualTo("RATE_INVALID"));
		assertThatThrownBy(() -> service.add(1, stt("0.000000001", null)))
				.satisfies(t -> assertThat(code(t)).isEqualTo("RATE_INVALID"));
		assertThatThrownBy(() -> service.add(1, new RateRequest("ZERODHA", null, null, Component.STT, Side.SELL,
				BigDecimal.ONE, null, null, null, null, null))).satisfies(t -> assertThat(code(t)).isEqualTo("RATE_INVALID"));
	}
}
