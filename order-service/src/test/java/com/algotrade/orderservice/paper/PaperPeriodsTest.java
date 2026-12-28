package com.algotrade.orderservice.paper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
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
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.paper.PaperPeriods.PeriodView;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradePlanRepository;

/** A reset keeps the old run's results as a closed period and starts the next. */
class PaperPeriodsTest {

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final PaperPeriodRepository repo = mock(PaperPeriodRepository.class);
	private final TradePlanRepository plans = mock(TradePlanRepository.class);
	private final List<PaperPeriod> table = new ArrayList<>();
	private final List<TradePlan> closed = new ArrayList<>();
	private final PaperPeriods periods = new PaperPeriods(repo, plans, clock);
	private PaperAccount account;

	@BeforeEach
	void setUp() {
		when(repo.save(any(PaperPeriod.class))).thenAnswer(call -> add(call.getArgument(0)));
		when(repo.saveAndFlush(any(PaperPeriod.class))).thenAnswer(call -> add(call.getArgument(0)));
		when(repo.findByUserIdAndEndedAtIsNull(anyLong()))
				.thenAnswer(call -> table.stream().filter(p -> p.getEndedAt() == null).findFirst());
		when(repo.findByUserIdOrderByNumberDesc(anyLong())).thenAnswer(
				call -> table.stream().sorted(Comparator.comparingInt(PaperPeriod::getNumber).reversed()).toList());
		when(plans.findByUserIdAndStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(eq(7L),
				eq(PlanStatus.CLOSED), any(), any())).thenAnswer(call -> {
					Instant from = call.getArgument(2);
					Instant to = call.getArgument(3);
					return closed.stream().filter(p -> !p.getClosedAt().isBefore(from) && p.getClosedAt().isBefore(to))
							.toList();
				});

		account = BeanUtils.instantiateClass(PaperAccount.class);
		ReflectionTestUtils.setField(account, "userId", 7L);
		account.reset(new BigDecimal("1000000"), clock.instant().minus(Duration.ofDays(30)));
		ReflectionTestUtils.setField(account, "createdAt", clock.instant().minus(Duration.ofDays(30)));
	}

	private PaperPeriod add(PaperPeriod p) {
		if (!table.contains(p)) {
			table.add(p);
		}
		return p;
	}

	private void closedPlan(String pnl, String charges) {
		TradePlan p = BeanUtils.instantiateClass(TradePlan.class);
		ReflectionTestUtils.setField(p, "userId", 7L);
		ReflectionTestUtils.setField(p, "status", PlanStatus.CLOSED);
		ReflectionTestUtils.setField(p, "realizedPnl", new BigDecimal(pnl));
		ReflectionTestUtils.setField(p, "charges", charges == null ? null : new BigDecimal(charges));
		ReflectionTestUtils.setField(p, "closedAt", clock.instant());
		closed.add(p);
	}

	@Test
	void theFirstPeriodIsMadeFromTheAccountAndCountsItsTrades() {
		closedPlan("400", "82.97");
		closedPlan("-150", "40.00");

		List<PeriodView> list = periods.list(account);

		assertThat(list).hasSize(1);
		PeriodView now = list.getFirst();
		assertThat(now.number()).isEqualTo(1);
		assertThat(now.current()).isTrue();
		assertThat(now.trades()).isEqualTo(2);
		assertThat(now.wins()).isEqualTo(1);
		assertThat(now.grossPnl()).isEqualByComparingTo("250");
		assertThat(now.charges()).isEqualByComparingTo("122.97");
		assertThat(now.netPnl()).isEqualByComparingTo("127.03");
	}

	@Test
	void aResetFreezesTheOldPeriodAndStartsTheNext() {
		closedPlan("400", "82.97");
		clock.advance(Duration.ofMinutes(1));

		periods.reset(account, new BigDecimal("500000"));
		account.reset(new BigDecimal("500000"), clock.instant());
		clock.advance(Duration.ofMinutes(1));
		closedPlan("-100", "30.00");

		List<PeriodView> list = periods.list(account);

		assertThat(list).extracting(PeriodView::number).containsExactly(2, 1);
		PeriodView next = list.get(0);
		PeriodView old = list.get(1);
		assertThat(next.current()).isTrue();
		assertThat(next.startingCapital()).isEqualByComparingTo("500000");
		assertThat(next.trades()).isEqualTo(1);
		assertThat(next.netPnl()).isEqualByComparingTo("-130");
		assertThat(old.current()).isFalse();
		assertThat(old.endedAt()).isNotNull();
		assertThat(old.trades()).isEqualTo(1);
		assertThat(old.netPnl()).isEqualByComparingTo("317.03");
		assertThat(old.cash()).isEqualByComparingTo("1000000"); // as the account stood at the reset
	}

	@Test
	void unknownChargesLeaveThePeriodsChargesUnknown() {
		closedPlan("400", null);

		PeriodView now = periods.list(account).getFirst();

		assertThat(now.grossPnl()).isEqualByComparingTo("400");
		assertThat(now.charges()).isNull();
		assertThat(now.netPnl()).isNull();
	}
}
