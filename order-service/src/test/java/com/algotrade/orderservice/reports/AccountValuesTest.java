package com.algotrade.orderservice.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerHolding;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.port.BrokerAccount;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.orderservice.trading.OrderManager;
import com.algotrade.orderservice.trading.PortfolioService;
import com.algotrade.orderservice.trading.TradingDtos.OwnPosition;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;
import com.algotrade.orderservice.trading.TradingException;

/** What an account is worth, read once or twice a day: everything counted once, and nothing made up. */
class AccountValuesTest {

	private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	private static final Instant YESTERDAY = Instant.parse("2026-12-22T05:00:00Z");
	private static final Instant TODAY = Instant.parse("2026-12-23T05:00:00Z");

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T10:10:00Z"), IST);
	private final BrokerSides sides = mock(BrokerSides.class);
	private final PortfolioService portfolio = mock(PortfolioService.class);
	private final BrokerAccount account = mock(BrokerAccount.class);
	private final OrderManager manager = mock(OrderManager.class);
	private final AccountValueRepository repository = mock(AccountValueRepository.class);
	private final List<AccountValue> kept = new ArrayList<>();
	private AccountValuer valuer;
	private AccountValues values;

	@BeforeEach
	void setUp() {
		when(sides.broker("ZERODHA")).thenReturn(TestBrokers.live("ZERODHA", TestBrokers.NO_PRICES, account));
		when(sides.codes()).thenReturn(List.of("ZERODHA"));
		when(account.availableFunds(anyLong(), any())).thenReturn(new BigDecimal("100000"));
		when(account.holdings(7L)).thenReturn(List.of(holding("NSE:TCS", 10, 5, "3000", "3200")));
		when(manager.traders()).thenReturn(List.of(7L));
		PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
		when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
		when(repository.save(any(AccountValue.class))).thenAnswer(call -> {
			if (!kept.contains(call.getArgument(0))) {
				kept.add(call.getArgument(0));
			}
			return call.getArgument(0);
		});
		when(repository.findByUserIdAndBrokerCodeAndDay(anyLong(), anyString(), any()))
				.thenAnswer(call -> kept.stream().filter(v -> v.getDay().equals(call.getArgument(2))).findFirst());
		valuer = new AccountValuer(sides, portfolio, clock);
		values = new AccountValues(sides, manager, valuer, repository, tx, clock);
	}

	private static BrokerHolding holding(String instrument, int quantity, int t1, String average, String last) {
		return new BrokerHolding(instrument, quantity, t1, new BigDecimal(average), last == null ? null : new BigDecimal(last),
				null, null);
	}

	private static OwnPosition position(String instrument, Product product, String margin, String pnl, Instant opened) {
		return new OwnPosition(1, "ZERODHA", instrument, Side.LONG, product, 1, BigDecimal.ONE, null, false, BigDecimal.ONE,
				pnl == null ? null : new BigDecimal(pnl), null, null, null, null, false, List.of(), opened,
				new BigDecimal(margin), null, null);
	}

	private void holds(OwnPosition... positions) {
		when(portfolio.valued(7, "ZERODHA")).thenReturn(List.of(positions));
	}

	@Test
	void cashMarginProfitAndHoldingsMakeTheTotal() {
		holds(position("NFO:NIFTY26DECFUT", Product.NRML, "120000", "-1500.50", YESTERDAY),
				position("NSE:TCS", Product.CNC, "30000", "2000", YESTERDAY), // in the holdings by now: not again
				position("NSE:INFY", Product.CNC, "15000", "100", TODAY)); // bought today: not in them yet
		PlanView waiting = mock(PlanView.class);
		when(waiting.brokerCode()).thenReturn("ZERODHA");
		when(waiting.margin()).thenReturn(new BigDecimal("5000"));
		when(portfolio.plans(anyLong(), any())).thenReturn(List.of(waiting));

		Valuation v = valuer.value(7, "ZERODHA").orElseThrow();

		assertThat(v.cash()).isEqualByComparingTo("100000");
		assertThat(v.usedMargin()).isEqualByComparingTo("140000");
		assertThat(v.positionsPnl()).isEqualByComparingTo("-1400.50");
		assertThat(v.holdingsCost()).isEqualByComparingTo("45000"); // the 5 awaiting delivery too
		assertThat(v.holdingsValue()).isEqualByComparingTo("48000");
		assertThat(v.total()).isEqualByComparingTo("286599.50");
	}

	@Test
	void withoutAPriceOrALoginThereIsNoValue() {
		holds(position("NSE:INFY", Product.MIS, "3000", null, TODAY));
		values.tick();
		assertThat(kept).isEmpty();

		holds();
		when(account.holdings(7L)).thenReturn(List.of(holding("NSE:TCS", 10, 0, "3000", null)));
		values.tick();
		assertThat(kept).isEmpty();

		when(account.availableFunds(anyLong(), any()))
				.thenThrow(new BrokerDataException(BrokerDataException.Reason.NOT_LOGGED_IN, "Log in to Zerodha."));
		values.tick();
		assertThat(kept).isEmpty();
	}

	@Test
	void theDaysLastReadingStays() {
		holds();
		values.tick();
		when(account.availableFunds(anyLong(), any())).thenReturn(new BigDecimal("90000"));
		clock.setInstant(Instant.parse("2026-12-23T18:10:00Z"));
		values.tick();
		clock.setInstant(Instant.parse("2026-12-24T10:10:00Z"));
		values.tick();

		// both sides are read here with the same mocks: one row a day either way
		assertThat(kept).extracting(AccountValue::getDay).containsExactly(LocalDate.of(2026, 12, 23), LocalDate.of(2026, 12, 24));
		assertThat(kept.getFirst().getValuation().cash()).isEqualByComparingTo("90000");
		assertThat(kept.getFirst().getReadAt()).isEqualTo(Instant.parse("2026-12-23T18:10:00Z"));
	}

	@Test
	void aReportCoversAYearAtMostInOrder() {
		LocalDate today = LocalDate.of(2026, 12, 23);

		assertThat(DayRange.last(30, null, null, today)).isEqualTo(new DayRange(LocalDate.of(2026, 11, 24), today));
		assertThat(DayRange.last(1, today.minusDays(2), null, today).days()).isEqualTo(3);
		assertThatThrownBy(() -> new DayRange(today, today.minusDays(1))).isInstanceOf(TradingException.class);
		assertThatThrownBy(() -> new DayRange(today.minusDays(366), today)).isInstanceOf(TradingException.class);
	}
}
