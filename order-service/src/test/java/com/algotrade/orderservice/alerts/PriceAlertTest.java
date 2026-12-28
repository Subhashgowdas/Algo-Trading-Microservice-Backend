package com.algotrade.orderservice.alerts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.alerts.PriceAlertDtos.AlertChange;
import com.algotrade.orderservice.alerts.PriceAlertDtos.NewAlert;
import com.algotrade.orderservice.alerts.PriceAlertDtos.PriceAlertView;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.PriceRead;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.trading.BrokerSides;
import com.algotrade.orderservice.trading.TradingException;

/** Price alerts from the trader's request to the crossing, on a live broker's prices as this test says them. */
class PriceAlertTest {

	private static final long USER = 7;
	private static final String INFY = "NSE:INFY";
	private static final String TCS = "NSE:TCS";

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-28T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final Map<String, String> last = new HashMap<>();
	private final List<PriceAlert> stored = new ArrayList<>();
	private final List<PriceAlertEvent> events = new ArrayList<>();
	private final List<PriceAlertView> told = new ArrayList<>();
	private final BrokerPrices prices = mock(BrokerPrices.class);
	private PriceAlertService service;
	private PriceAlertWatch watch;

	@BeforeEach
	void setUp() {
		when(prices.read(anyLong(), any())).thenAnswer(call -> new PriceRead(call.<Collection<String>>getArgument(1).stream()
				.filter(last::containsKey).collect(Collectors.toMap(name -> name,
						name -> new DayQuote(name, new BigDecimal(last.get(name)), null, clock.instant()))), null, false));
		PriceAlertRepository alerts = mock(PriceAlertRepository.class);
		when(alerts.saveAndFlush(any())).thenAnswer(call -> {
			PriceAlert alert = call.getArgument(0);
			if (alert.getId() == null) {
				ReflectionTestUtils.setField(alert, "id", stored.size() + 1L);
				stored.add(alert);
			}
			return alert;
		});
		// The tests run on the live side only: paper has none.
		when(alerts.findByActiveTrue()).thenAnswer(call -> ModeContext.require() == TradingMode.LIVE
				? stored.stream().filter(PriceAlert::isActive).toList() : List.of());
		when(alerts.findById(anyLong())).thenAnswer(call -> byId(call.getArgument(0)));
		when(alerts.findByIdAndUserId(anyLong(), anyLong())).thenAnswer(call -> byId(call.getArgument(0))
				.filter(alert -> alert.getUserId() == call.<Long>getArgument(1)));
		when(alerts.countByUserId(anyLong())).thenAnswer(call -> (long) stored.size());
		when(alerts.findFirstByUserIdAndBrokerCodeAndInstrumentAndPrice(anyLong(), anyString(), anyString(), any()))
				.thenAnswer(call -> stored.stream().filter(alert -> alert.getInstrument().equals(call.getArgument(2))
						&& alert.getPrice().compareTo(call.getArgument(3)) == 0).findFirst());
		org.mockito.Mockito.doAnswer(call -> stored.remove(call.<PriceAlert>getArgument(0))).when(alerts).delete(any());
		PriceAlertEventRepository kept = mock(PriceAlertEventRepository.class);
		when(kept.save(any())).thenAnswer(call -> {
			events.add(call.getArgument(0));
			return call.getArgument(0);
		});
		PriceAlertProperties settings = new PriceAlertProperties(2, Duration.ofMinutes(1), Duration.ofSeconds(15));
		BrokerRegistry registry = TestBrokers.registry(TestBrokers.live("ZERODHA", prices));
		service = new PriceAlertService(alerts, kept, new BrokerSides(registry), settings,
				event -> told.add(((PriceAlertTold) event).alert()), clock);
		watch = new PriceAlertWatch(alerts, service, registry, settings, clock);
	}

	private Optional<PriceAlert> byId(long id) {
		return stored.stream().filter(alert -> alert.getId() == id).findFirst();
	}

	private PriceAlertView create(String instrument, String price) {
		return ModeContext.call(TradingMode.LIVE, () -> service.create(USER, new NewAlert(null, instrument, new BigDecimal(price))));
	}

	private PriceAlertView change(long id, String price, Boolean active) {
		return ModeContext.call(TradingMode.LIVE, () -> service.change(USER, id,
				new AlertChange(price == null ? null : new BigDecimal(price), active)));
	}

	private void tickAt(String instrument, String price) {
		last.put(instrument, price);
		clock.advance(Duration.ofSeconds(2));
		watch.tick();
	}

	@Test
	void itTellsOnceWhenThePriceCrossesFromEitherSide() {
		create("nse:infy", "1500");
		tickAt(INFY, "1490");
		tickAt(INFY, "1499.95");
		assertThat(told).isEmpty();

		tickAt(INFY, "1500");
		assertThat(told).singleElement().satisfies(alert -> {
			assertThat(alert.active()).isFalse();
			assertThat(alert.brokerCode()).isEqualTo("ZERODHA");
			assertThat(alert.triggeredPrice()).isEqualByComparingTo("1500");
		});
		assertThat(events).singleElement().satisfies(event -> assertThat(event.isRising()).isTrue());

		tickAt(INFY, "1490"); // it has told: off until the trader turns it on
		assertThat(told).hasSize(1);

		change(1, null, true);
		tickAt(INFY, "1510");
		tickAt(INFY, "1480"); // jumped past it between two reads
		assertThat(told).hasSize(2);
		assertThat(events.getLast().isRising()).isFalse();
	}

	@Test
	void anAlertAtTheLastPriceWaitsForTheMarketToLeaveIt() {
		create(INFY, "1500");
		tickAt(INFY, "1500");
		assertThat(told).isEmpty();
		tickAt(INFY, "1501");
		tickAt(INFY, "1500");
		assertThat(told).hasSize(1);
	}

	@Test
	void aMovedAlertIsWatchedAfreshAndAPausedOneNotAtAll() {
		create(INFY, "1500");
		tickAt(INFY, "1490");
		change(1, "1480", null); // dragged below the market
		tickAt(INFY, "1495");
		assertThat(told).isEmpty();

		assertThat(change(1, null, false).active()).isFalse();
		tickAt(INFY, "1470");
		assertThat(told).isEmpty();
	}

	@Test
	void withoutPricesNothingIsTold() {
		create(INFY, "1500");
		watch.tick();
		assertThat(told).isEmpty();
	}

	@Test
	void theSamePriceTwiceIsOneAlertAndAnotherMovedOntoItReplacesIt() {
		assertThat(create(INFY, "1500").id()).isEqualTo(create(INFY, "1500.00").id());
		create(INFY, "1510");
		assertThatThrownBy(() -> create(TCS, "3000")).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("PRICE_ALERT_LIMIT"));

		change(2, "1500", null);
		assertThat(stored).singleElement().satisfies(alert -> assertThat(alert.getId()).isEqualTo(2));
	}

	@Test
	void anotherUsersAlertIsNotFound() {
		create(INFY, "1500");
		assertThatThrownBy(() -> service.delete(8, 1)).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getCode()).isEqualTo("PRICE_ALERT_NOT_FOUND"));
	}

	@Test
	void aMarketThatStandsStillIsReadLessOftenUntilItMoves() {
		create(INFY, "1500");
		for (int i = 0; i < 31; i++) { // a minute of the same price
			tickAt(INFY, "1490");
		}
		verify(prices, times(31)).read(anyLong(), any());
		tickAt(INFY, "1490");
		tickAt(INFY, "1490");
		verify(prices, times(31)).read(anyLong(), any());

		clock.advance(Duration.ofSeconds(12));
		tickAt(INFY, "1501");
		assertThat(told).hasSize(1);
	}
}
