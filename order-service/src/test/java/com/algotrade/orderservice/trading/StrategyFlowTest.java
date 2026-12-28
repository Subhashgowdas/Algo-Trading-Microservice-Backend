package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.PriceRead;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.config.MarketHoursProperties;
import com.algotrade.orderservice.config.StrategyProperties;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.discipline.StrategyDecision;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/** An option strategy at a live broker that does what the test says: opened, watched and closed as one. */
class StrategyFlowTest {

	private static final String CALL_BOUGHT = "NFO:NIFTY26DEC24200CE";
	private static final String CALL_SOLD = "NFO:NIFTY26DEC24000CE";
	private static final String PUT_SOLD = "NFO:NIFTY26DEC24000PE";
	private static final String PUT_BOUGHT = "NFO:NIFTY26DEC23800PE";
	private static final Map<String, String> PRICES = Map.of(CALL_BOUGHT, "60", CALL_SOLD, "150", PUT_SOLD, "140",
			PUT_BOUGHT, "55");

	private final ScriptedBroker broker = new ScriptedBroker();
	/** What the broker's prices are now; a leg left out has none. */
	private final Map<String, String> last = new HashMap<>(PRICES);
	private final TradingHarness h = new TradingHarness(broker.broker().toBuilder().prices(prices()).build());
	private final StrategyWatch watch;

	{
		broker.listener = h.manager;
		watch = new StrategyWatch(h.manager, h.strategyRepository(), h.planRepository(), h.registry, h.journal,
				StrategyProperties.defaults(),
				new MarketHours(MarketHoursProperties.defaults(), new TradingProperties(ZoneId.of("Asia/Kolkata"))), h.clock);
	}

	private BrokerPrices prices() {
		BrokerPrices feed = mock(BrokerPrices.class);
		when(feed.read(anyLong(), any())).thenAnswer(call -> {
			Map<String, DayQuote> quotes = new HashMap<>();
			last.forEach((name, price) -> quotes.put(name, new DayQuote(name, new BigDecimal(price), null, h.clock.instant())));
			return new PriceRead(quotes, last.isEmpty() ? "log in to Fake" : null, last.isEmpty());
		});
		return feed;
	}

	// ---------------------------------------------------------------- opening

	@Test
	void theBoughtLegsGoFirstAndTheSoldOnesOnceThoseHaveFilled() {
		long id = condor("5000", "4000");
		assertThat(sent()).containsExactly(CALL_BOUGHT, PUT_BOUGHT);

		fillEntry(id, CALL_BOUGHT);
		assertThat(sent()).as("one bought leg still waits").hasSize(2);
		fillEntry(id, PUT_BOUGHT);
		assertThat(sent()).containsExactly(CALL_BOUGHT, PUT_BOUGHT, CALL_SOLD, PUT_SOLD);
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.PLACING);

		fillEntry(id, CALL_SOLD);
		fillEntry(id, PUT_SOLD);
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.OPEN);
		assertThat(h.strategy(id).getDueAt()).isNull();
		assertThat(broker.placed).as("a leg has no stop or target order of its own").hasSize(4);
	}

	@Test
	void itsMarginAndRiskAreSharedByItsLegs() {
		long id = condor(null, null);

		assertThat(h.legsOf(id)).extracting(TradePlan::getBlockedAmount).usingElementComparator(BigDecimal::compareTo)
				.containsExactly(bd("4500"), bd("19500"), bd("18000"), bd("6000"));
		assertThat(h.legsOf(id).stream().map(TradePlan::getRiskAmount).reduce(BigDecimal::add)).get()
				.isEqualTo(new BigDecimal("1875.00"));
	}

	@Test
	void theSameKeyAgainPlacesNothing() {
		long id = condor(null, null);

		assertThat(condor(null, null)).isEqualTo(id);
		assertThat(sent()).hasSize(2);
		assertThat(h.strategies).hasSize(1);
	}

	@Test
	void aRefusedStrategyIsNotStored() {
		StrategyLifecycle.Placed placed = h.manager.placeStrategy(TradingHarness.USER, draft(null, null), "strategy-0002",
				account -> new StrategyDecision(false, bd("1875"), bd("1875"), null, bd("3600000"), bd("48000"), null, List.of()));

		assertThat(placed.strategyId()).isNull();
		assertThat(h.strategies).isEmpty();
		assertThat(h.plans).isEmpty();
	}

	@Test
	void aSoldLegTheBrokerRefusesClosesWhatHadFilled() {
		long id = condor(null, null);
		fillEntry(id, CALL_BOUGHT);
		broker.then(ScriptedBroker.Next.REJECT);
		fillEntry(id, PUT_BOUGHT); // the first sold leg is refused; the second one's entry is taken back

		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.CLOSING);
		assertThat(h.strategy(id).getExitReason()).isEqualTo(ExitReason.UNWOUND);
		assertThat(h.strategy(id).getStatusMessage()).contains(CALL_SOLD, "Insufficient margin");
		assertThat(leg(id, PUT_SOLD).getStatus()).isEqualTo(PlanStatus.CANCELLED);

		fillExit(id, CALL_BOUGHT, "59");
		fillExit(id, PUT_BOUGHT, "54");
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.FAILED);
		assertThat(leg(id, CALL_BOUGHT).getExitReason()).isEqualTo(ExitReason.UNWOUND);
		assertThat(h.legsOf(id)).noneMatch(leg -> leg.getStatus().isActive());
	}

	@Test
	void notWholeInTimeItIsClosedAgainAndWhatWasNotSentNeverGoes() {
		long id = condor(null, null);
		fillEntry(id, CALL_BOUGHT);

		h.clock.advance(Duration.ofSeconds(29));
		watch.tick();
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.PLACING);
		h.clock.advance(Duration.ofSeconds(1));
		watch.tick();

		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.CLOSING);
		assertThat(h.strategy(id).getStatusMessage()).contains(PUT_BOUGHT, "30 s");
		assertThat(leg(id, PUT_BOUGHT).getStatus()).isEqualTo(PlanStatus.CANCELLED);
		assertThat(leg(id, CALL_SOLD).getStatus()).isEqualTo(PlanStatus.CANCELLED);
		assertThat(sent()).doesNotContain(CALL_SOLD, PUT_SOLD);
		fillExit(id, CALL_BOUGHT, "59");
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.FAILED);
	}

	@Test
	void theKillSwitchClosesAStrategyThatIsNotWhole() {
		long id = condor(null, null);

		live(() -> h.manager.cancelWaitingEntries(TradingHarness.USER, ScriptedBroker.CODE, "two losses"));

		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.FAILED);
		assertThat(h.legsOf(id)).allMatch(leg -> leg.getStatus() == PlanStatus.CANCELLED);
	}

	// ---------------------------------------------------------------- closing

	@Test
	void theSoldLegsCloseFirstAndTheBoughtOnesOnceNothingSoldIsLeft() {
		long id = open(null, null);

		live(() -> h.manager.exitStrategy(TradingHarness.USER, id));
		assertThat(exitsSent(id)).containsExactly(CALL_SOLD, PUT_SOLD);
		fillExit(id, CALL_SOLD, "120");
		assertThat(exitsSent(id)).hasSize(2);
		fillExit(id, PUT_SOLD, "120");
		assertThat(exitsSent(id)).containsExactlyInAnyOrder(CALL_SOLD, PUT_SOLD, CALL_BOUGHT, PUT_BOUGHT);
		fillExit(id, CALL_BOUGHT, "50");
		fillExit(id, PUT_BOUGHT, "50");

		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.CLOSED);
		assertThat(h.strategy(id).getExitReason()).isEqualTo(ExitReason.MANUAL);
		assertThat(h.legsOf(id).stream().map(TradePlan::getRealizedPnl).reduce(BigDecimal::add).orElseThrow())
				.isEqualByComparingTo("2625"); // (30 + 20 - 10 - 5) x 75
		h.legsOf(id).forEach(leg -> assertThat(h.journalDifferences(leg.getId())).isEmpty());
	}

	@Test
	void itsCombinedLossClosesItNotTheLossOfOneLeg() {
		long id = open("3000", null);

		last.put(CALL_SOLD, "210"); // -4,500 on that leg, +2,250 on its cover
		last.put(CALL_BOUGHT, "90");
		watch.tick();
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.OPEN);

		last.put(CALL_SOLD, "220"); // -5,250 + 2,250 = -3,000
		watch.tick();
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.CLOSING);
		assertThat(h.strategy(id).getExitReason()).isEqualTo(ExitReason.STOP);
		assertThat(h.strategy(id).getStatusMessage()).contains("3000");
		assertThat(exitsSent(id)).containsExactly(CALL_SOLD, PUT_SOLD);
	}

	@Test
	void itsCombinedProfitReachesTheTargetWithWhatClosedLegsMade() {
		long id = open(null, "4000");
		live(() -> h.manager.exit(TradingHarness.USER, leg(id, CALL_SOLD).getId()));
		fillExit(id, CALL_SOLD, "110"); // +3,000 kept

		watch.tick();
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.OPEN);
		last.put(PUT_SOLD, "126"); // +1,050
		watch.tick();
		assertThat(h.strategy(id).getExitReason()).isEqualTo(ExitReason.TARGET);
	}

	@Test
	void anExitThatFailsIsTriedAgainEachTimeLater() {
		long id = open(null, null);
		broker.then(ScriptedBroker.Next.REJECT, ScriptedBroker.Next.REJECT, ScriptedBroker.Next.REJECT, ScriptedBroker.Next.REJECT);
		live(() -> h.manager.exitStrategy(TradingHarness.USER, id)); // both market exits refused, no price for a limit one

		assertThat(leg(id, CALL_SOLD).isExitRequested()).isFalse();
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.CLOSING);
		int before = broker.placed.size();
		h.clock.advance(Duration.ofSeconds(59));
		watch.tick();
		assertThat(broker.placed).hasSize(before);
		h.clock.advance(Duration.ofSeconds(1));
		watch.tick();
		assertThat(broker.placed.size()).isGreaterThan(before);
		assertThat(h.strategy(id).getDueAt()).isAfter(h.clock.instant().plus(Duration.ofMinutes(1)));
	}

	@Test
	void theBrokersSquareOffIsAheadOfForAllLegsTogether() {
		long id = open(null, null);

		live(() -> h.manager.squareOff(TradingHarness.USER, leg(id, CALL_BOUGHT).getId()));

		assertThat(h.strategy(id).getExitReason()).isEqualTo(ExitReason.SQUARE_OFF);
		assertThat(exitsSent(id)).containsExactly(CALL_SOLD, PUT_SOLD);
	}

	// ---------------------------------------------------------------- watching

	@Test
	void withoutPricesTheTraderIsToldOnce() {
		long id = open("3000", null);
		watch.tick();
		last.clear();
		watch.tick();
		assertThat(alerts()).isZero();

		h.clock.advance(Duration.ofMinutes(1));
		watch.tick();
		watch.tick();
		assertThat(alerts()).isEqualTo(1);
		assertThat(h.events.getLast().getDetail()).contains("not watched", "log in to Fake");
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.OPEN);
	}

	@Test
	void nothingIsWatchedWhileTheExchangeIsClosed() {
		long id = open("3000", null);
		h.clock.advance(Duration.ofHours(5).plusMinutes(15)); // 15:45 IST
		last.put(CALL_SOLD, "400");
		watch.tick();
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.OPEN);

		h.clock.advance(Duration.ofHours(18)); // 09:30 the next day, a Friday
		watch.tick();
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.CLOSING);
	}

	// ---------------------------------------------------------------- changing

	@Test
	void aNewStopLossMayLowerTheRiskOnly() {
		long id = open("1000", null);

		live(() -> h.manager.changeStrategy(TradingHarness.USER, id, bd("800"), bd("2500")));
		assertThat(h.strategy(id).getRiskAmount()).isEqualByComparingTo("800");
		assertThat(h.strategy(id).getTarget()).isEqualByComparingTo("2500");
		assertThat(h.legsOf(id)).extracting(TradePlan::getRiskAmount).allMatch(risk -> risk.compareTo(bd("200")) == 0);

		assertThatThrownBy(() -> live(() -> h.manager.changeStrategy(TradingHarness.USER, id, null, null)))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("CHANGE_REFUSED"));
	}

	// ---------------------------------------------------------------- helpers

	private long condor(String stopLoss, String target) {
		return h.manager.placeStrategy(TradingHarness.USER, draft(stopLoss, target), "strategy-0001",
				account -> new StrategyDecision(true, bd(stopLoss == null ? "1875" : stopLoss).min(bd("1875")).setScale(2),
						bd("1875.00"), bd("13125"), bd("3600000"), bd("48000"), bd("600000"), List.of())).strategyId();
	}

	private long open(String stopLoss, String target) {
		long id = condor(stopLoss, target);
		List.of(CALL_BOUGHT, PUT_BOUGHT, CALL_SOLD, PUT_SOLD).forEach(name -> fillEntry(id, name));
		assertThat(h.strategy(id).getStatus()).isEqualTo(StrategyStatus.OPEN);
		return id;
	}

	/** Own margins 3 : 13 : 12 : 4 (thousands), of ₹48,000 together. */
	private static StrategyDraft draft(String stopLoss, String target) {
		return new StrategyDraft(ScriptedBroker.CODE, "Iron condor", "NIFTY", Product.NRML,
				stopLoss == null ? null : bd(stopLoss), target == null ? null : bd(target),
				List.of(leg(CALL_BOUGHT, Side.LONG, "3000"), leg(CALL_SOLD, Side.SHORT, "13000"),
						leg(PUT_SOLD, Side.SHORT, "12000"), leg(PUT_BOUGHT, Side.LONG, "4000")));
	}

	private static StrategyDraft.Leg leg(String name, Side side, String ownMargin) {
		BigDecimal price = bd(PRICES.get(name));
		String type = name.substring(name.length() - 2);
		InstrumentSnapshot contract = new InstrumentSnapshot(ScriptedBroker.CODE, java.time.Instant.EPOCH, "NIFTY", type,
				LocalDate.parse("2026-12-31"), bd(name.substring(name.length() - 7, name.length() - 2)), 75, SettlementType.CASH,
				"NSE:NIFTY 50");
		return new StrategyDraft.Leg(new PlanRequest(ScriptedBroker.CODE, name, side, EntryType.LIMIT, price, null, null, 75,
				new EntryChoices(Product.NRML, null, null, null, null)), new PlanFacts(price, bd("0.05"), contract, "NIFTY", 5),
				BigDecimal.ONE, bd(ownMargin));
	}

	private TradePlan leg(long id, String name) {
		return h.legsOf(id).stream().filter(leg -> leg.getInstrument().equals(name)).findFirst().orElseThrow();
	}

	private void fillEntry(long id, String name) {
		broker.fill(h.order(leg(id, name).getId(), OrderRole.ENTRY).getTag(), PRICES.get(name));
	}

	private void fillExit(long id, String name, String price) {
		broker.fill(h.order(leg(id, name).getId(), OrderRole.EXIT).getTag(), price);
	}

	private List<String> sent() {
		return broker.placed.stream().map(order -> order.instrument()).toList();
	}

	private List<String> exitsSent(long id) {
		List<Long> legs = h.legsOf(id).stream().map(TradePlan::getId).toList();
		return h.orders.stream().filter(order -> legs.contains(order.getPlanId()) && order.getRole() == OrderRole.EXIT)
				.map(BrokerOrder::getInstrument).toList();
	}

	private long alerts() {
		return h.events.stream().filter(event -> event.getType().equals(JournalEvent.STRATEGY_UNWATCHED.name())).count();
	}

	private static void live(Runnable action) {
		ModeContext.run(TradingMode.LIVE, action);
	}

	private static BigDecimal bd(String value) {
		return new BigDecimal(value);
	}
}
