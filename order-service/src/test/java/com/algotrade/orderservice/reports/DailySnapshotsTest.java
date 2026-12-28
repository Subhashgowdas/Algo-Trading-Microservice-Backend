package com.algotrade.orderservice.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.algotrade.orderservice.charges.ChargeAdjustment;
import com.algotrade.orderservice.charges.ChargeAdjustmentRepository;
import com.algotrade.orderservice.charges.Charged;
import com.algotrade.orderservice.charges.ChargesCalculator.Breakdown;
import com.algotrade.orderservice.charges.FillCharge;
import com.algotrade.orderservice.charges.FillChargeRepository;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccountRepository;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradePlanRepository;
import com.algotrade.orderservice.trading.TradingException;

/** Each finished day's results, per trader and account, written once on the side they belong to. */
class DailySnapshotsTest {

	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final LocalDate DAY = LocalDate.of(2026, 12, 22);

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T01:35:00Z"), IST); // 07:05 IST
	private final TradePlanRepository plans = mock(TradePlanRepository.class);
	private final FillChargeRepository fills = mock(FillChargeRepository.class);
	private final com.algotrade.orderservice.charges.ChargeAdjustmentRepository adjustmentRepo = mock(
			com.algotrade.orderservice.charges.ChargeAdjustmentRepository.class);
	private final com.algotrade.orderservice.charges.ExpirySettlementRepository settlementRepo = mock(
			com.algotrade.orderservice.charges.ExpirySettlementRepository.class);
	private final DailySnapshotRepository repo = mock(DailySnapshotRepository.class);
	private final PaperAccountRepository accounts = mock(PaperAccountRepository.class);
	private final List<DailySnapshot> written = new ArrayList<>();
	private final List<TradingMode> modesSeen = new ArrayList<>();
	private final List<List<String>> windows = new ArrayList<>();
	private DailySnapshots snapshots;

	@BeforeEach
	void setUp() {
		PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
		when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
		when(repo.save(any(DailySnapshot.class))).thenAnswer(call -> {
			written.add(call.getArgument(0));
			return call.getArgument(0);
		});
		when(plans.findByStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(any(), any(), any()))
				.thenAnswer(call -> {
					modesSeen.add(ModeContext.require());
					windows.add(List.of(call.getArgument(0).toString(), call.getArgument(1).toString(), call.getArgument(2).toString()));
					return List.of(plan(7, "PAPER", "400"), plan(7, "PAPER", "-150"), plan(8, "PAPER", "0"));
				});
		List<FillCharge> dayFills = List.of(fill(7, "PAPER", "30.34"), fill(7, "PAPER", "52.63"), fill(8, "PAPER", null),
				fill(9, "PAPER", "10.00"));
		when(fills.findByFilledAtGreaterThanEqualAndFilledAtLessThanOrderById(any(), any())).thenReturn(dayFills);
		com.algotrade.orderservice.charges.ChargeAdjustment sameDay = mock(com.algotrade.orderservice.charges.ChargeAdjustment.class);
		when(sameDay.getUserId()).thenReturn(7L);
		when(sameDay.getBrokerCode()).thenReturn("PAPER");
		charged(sameDay, "-11.50");
		when(adjustmentRepo.findByAtGreaterThanEqualAndAtLessThanOrderById(any(), any())).thenReturn(List.of(sameDay));
		PaperAccount account = BeanUtils.instantiateClass(PaperAccount.class);
		account.reset(new BigDecimal("1000167.03"), clock.instant());
		when(accounts.findById(7L)).thenReturn(Optional.of(account));
		snapshots = new DailySnapshots(new TradeResults(plans, fills, adjustmentRepo, settlementRepo,
				mock(com.algotrade.orderservice.charges.HoldingCostRepository.class), new TradingProperties(IST)),
				repo, accounts, tx, new TradingProperties(IST), clock);
	}

	private static TradePlan plan(long user, String broker, String pnl) {
		TradePlan p = BeanUtils.instantiateClass(TradePlan.class);
		ReflectionTestUtils.setField(p, "userId", user);
		ReflectionTestUtils.setField(p, "brokerCode", broker);
		ReflectionTestUtils.setField(p, "realizedPnl", new BigDecimal(pnl));
		return p;
	}

	private static FillCharge fill(long user, String broker, String total) {
		FillCharge c = mock(FillCharge.class);
		when(c.getUserId()).thenReturn(user);
		when(c.getBrokerCode()).thenReturn(broker);
		charged(c, total);
		return c;
	}

	private static void charged(Charged row, String total) {
		BigDecimal t = total == null ? null : new BigDecimal(total);
		BigDecimal zero = BigDecimal.ZERO;
		when(row.getTotal()).thenReturn(t);
		when(row.breakdown()).thenReturn(new Breakdown(zero, zero, zero, zero, zero, zero, zero, zero, zero,
				t == null ? zero : t, List.of()));
		when(row.getPledge()).thenReturn(zero);
		when(row.getInterest()).thenReturn(zero);
	}

	private DailySnapshot of(long user) {
		return written.stream().filter(s -> s.getUserId() == user).findFirst().orElseThrow();
	}

	@Test
	void aDayIsItsClosedTradesAndItsFillsCharges() {
		assertThat(snapshots.write(TradingMode.PAPER, DAY, true)).isEqualTo(3);

		assertThat(modesSeen).containsExactly(TradingMode.PAPER);
		assertThat(windows).containsExactly(List.of(PlanStatus.CLOSED.toString(), "2026-12-21T18:30:00Z", "2026-12-22T18:30:00Z"));
		DailySnapshot seven = of(7);
		assertThat(seven.getDay()).isEqualTo(DAY);
		assertThat(seven.getTrades()).isEqualTo(2);
		assertThat(seven.getWins()).isEqualTo(1);
		assertThat(seven.getLosses()).isEqualTo(1);
		assertThat(seven.getGrossPnl()).isEqualByComparingTo("250");
		assertThat(seven.getCharges()).isEqualByComparingTo("71.47"); // 30.34 + 52.63, less 11.50 given back
		assertThat(seven.getNetPnl()).isEqualByComparingTo("178.53");
		assertThat(seven.getFills()).isEqualTo(2); // a correction is no fill
		assertThat(seven.getCashEnd()).isEqualByComparingTo("1000167.03");

		DailySnapshot eight = of(8); // a fill with unknown charges: the day's charges are unknown
		assertThat(eight.getTrades()).isEqualTo(1);
		assertThat(eight.getWins() + eight.getLosses()).isZero();
		assertThat(eight.getCharges()).isNull();
		assertThat(eight.getNetPnl()).isNull();
		assertThat(eight.getCashEnd()).isNull(); // no account

		DailySnapshot nine = of(9); // only fills that day (a trade still open)
		assertThat(nine.getTrades()).isZero();
		assertThat(nine.getNetPnl()).isEqualByComparingTo("-10.00");
	}

	@Test
	void whatAContractSettledAtExpiryCostIsInItsDaysCharges() {
		var exercised = mock(com.algotrade.orderservice.charges.ExpirySettlement.class);
		when(exercised.getUserId()).thenReturn(7L);
		when(exercised.getBrokerCode()).thenReturn("PAPER");
		charged(exercised, "9.83");
		var delivered = mock(com.algotrade.orderservice.charges.ExpirySettlement.class);
		when(delivered.getUserId()).thenReturn(9L);
		when(delivered.getBrokerCode()).thenReturn("PAPER");
		when(delivered.getTotal()).thenReturn(null); // not recorded
		when(settlementRepo.findBySettledAtGreaterThanEqualAndSettledAtLessThanOrderById(any(), any()))
				.thenReturn(List.of(exercised, delivered));

		snapshots.write(TradingMode.PAPER, DAY, true);

		assertThat(of(7).getCharges()).isEqualByComparingTo("81.30"); // 71.47 + 9.83
		assertThat(of(7).getFills()).isEqualTo(2); // a settlement is no fill
		assertThat(of(9).getCharges()).isNull();
	}

	@Test
	void aSnapshotIsWrittenOnce() {
		when(repo.existsByUserIdAndBrokerCodeAndDay(7L, "PAPER", DAY)).thenReturn(true);

		assertThat(snapshots.write(TradingMode.PAPER, DAY, true)).isEqualTo(2);
		assertThat(written).noneMatch(s -> s.getUserId() == 7);
	}

	@Test
	void liveKeepsNoCash() {
		snapshots.write(TradingMode.LIVE, DAY, true);

		assertThat(modesSeen).containsExactly(TradingMode.LIVE);
		assertThat(written).allMatch(s -> s.getCashEnd() == null);
	}

	@Test
	void theHourlyCatchUpLooksAtTheLastWeekOnBothSides() {
		snapshots.tick();

		assertThat(modesSeen).hasSize(DailySnapshots.DAYS * 2);
		assertThat(modesSeen).containsOnly(TradingMode.PAPER, TradingMode.LIVE);
		assertThat(windows.getFirst().get(1)).isEqualTo("2026-12-15T18:30:00Z"); // 7 days back, oldest first
		assertThat(windows.getLast().get(1)).isEqualTo("2026-12-21T18:30:00Z"); // yesterday
	}

	@Test
	void theSnapshotsListIsBoundedByItsRange() {
		SnapshotController controller = new SnapshotController(repo, clock);
		when(repo.findByUserIdAndDayBetweenOrderByDayAscBrokerCodeAsc(anyLong(), any(), any())).thenReturn(List.of());

		assertThat(controller.list(user(), DAY, DAY, null)).isEmpty();
		assertThatThrownBy(() -> controller.list(user(), DAY, DAY.minusDays(1), null)).isInstanceOf(TradingException.class);
		assertThatThrownBy(() -> controller.list(user(), DAY.minusDays(366), DAY, null))
				.isInstanceOf(TradingException.class);
		assertThat(controller.list(user(), DAY.minusDays(365), DAY, "paper")).isEmpty();
	}

	private static com.algotrade.security.AuthenticatedUser user() {
		return new com.algotrade.security.AuthenticatedUser(7, "seven@example.test", java.util.Set.of(), java.util.Set.of());
	}
}
