package com.algotrade.orderservice.discipline;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A change may lower the risk or the money set aside, never raise them; the plan keeps its shape
 * and, while it waits, its reward to risk; once open, the stop only tightens.
 */
class ChangeReviewTest {

	static final Instant NOW = Instant.parse("2026-12-17T05:00:00Z");
	static final TradingRules RULES = DisciplineEngineTest.DEFAULTS; // reward to risk ≥ 1.5, band 2%, price ≤ 3 s old
	static final Quote AT_100 = new Quote("NSE:INFY", bd("100"), NOW.minusSeconds(1));
	static final Listing TICK_05 = new Listing.Listed("Zerodha", bd("0.05"), 1, null);

	/** Waiting: buy 10 at a 99 limit, stop 97, target 105; risk 20, a ₹990 position. */
	static PlanChange waiting(String entry, String stop, String target) {
		return new PlanChange(Side.LONG, EntryType.LIMIT, false, prices("99", null, "97", "105"),
				prices(entry, null, stop, target), 10, bd("20"), false, null);
	}

	/** Open: bought 10 at 100, stop 98, target 104; risk 20. */
	static PlanChange open(String stop, String target) {
		return new PlanChange(Side.LONG, EntryType.MARKET, true, prices(null, null, "98", "104"),
				prices(null, null, stop, target), 10, bd("20"), false, null);
	}

	static List<String> failed(PlanChange change, Quote quote, Listing listing) {
		return DisciplineEngine.reviewChange(change, RULES, quote, listing, null, NOW).stream().filter(c -> !c.passed())
				.map(Check::code).toList();
	}

	@Test
	void aTighterStopOrALowerBuyLimitIsAllowed() {
		assertThat(failed(waiting(null, "97.5", null), null, null)).isEmpty(); // no price needed: only the plan changes
		assertThat(failed(waiting("98.5", "96.5", null), AT_100, TICK_05)).isEmpty();
	}

	@Test
	void whileWaitingTheRiskAndTheMoneySetAsideCannotRise() {
		assertThat(failed(waiting(null, "96", null), null, null)).containsExactly("RISK_NOT_RAISED");
		assertThat(failed(waiting("99.5", "97.5", "105"), AT_100, null)).containsExactly("POSITION_NOT_RAISED");
	}

	@Test
	void whileWaitingThePlanKeepsItsShapeAndItsRewardToRisk() {
		assertThat(failed(waiting(null, null, "101.5"), null, null)).containsExactly("REWARD_TO_RISK");
		assertThat(failed(waiting(null, "99.5", null), null, null)).contains("CHANGE_SHAPE");
	}

	@Test
	void aNewLimitNeedsAFreshPriceAndStaysInTheBand() {
		assertThat(failed(waiting("98.5", null, null), null, null)).containsExactly("PRICE_AVAILABLE");
		assertThat(failed(waiting("97", "95.5", "105"), AT_100, null)).doesNotContain("PRICE_BAND"); // waits for a better price
		assertThat(failed(waiting("103", "101.5", "110"), AT_100, null)).contains("PRICE_BAND");
	}

	@Test
	void aWaitingGttEntryMayMoveFarFromThePrice() {
		PlanChange gtt = new PlanChange(Side.LONG, EntryType.LIMIT, false, prices("99", null, "97", "105"),
				prices("90", null, "88.5", "96"), 10, bd("20"), true, null);

		assertThat(failed(gtt, AT_100, TICK_05)).doesNotContain("PRICE_BAND").isEmpty();
	}

	@Test
	void onceOpenTheStopOnlyTightens() {
		assertThat(failed(open("99", null), AT_100, null)).isEmpty();
		assertThat(failed(open("97", null), AT_100, null)).containsExactly("STOP_TIGHTER");
	}

	@Test
	void onceOpenStopAndTargetStayOnTheirSideOfTheLastPrice() {
		assertThat(failed(open("100.5", null), AT_100, null)).containsExactly("CHANGE_SHAPE");
		assertThat(failed(open(null, "99"), AT_100, null)).containsExactly("CHANGE_SHAPE");
		assertThat(failed(open(null, "102"), AT_100, null)).isEmpty(); // a nearer target adds no risk
		assertThat(failed(open("99", null), null, null)).containsExactly("PRICE_AVAILABLE");
	}

	@Test
	void newPricesMustBeOnTheTick() {
		assertThat(failed(open("99.03", null), AT_100, TICK_05)).containsExactly("TICK_SIZE");
	}

	@Test
	void aShortIsTheMirror() {
		PlanPrices now = prices(null, null, "102", "96");
		PlanChange tighter = new PlanChange(Side.SHORT, EntryType.MARKET, true, now, prices(null, null, "101", null), 10,
				bd("20"), false, null);
		PlanChange wider = new PlanChange(Side.SHORT, EntryType.MARKET, true, now, prices(null, null, "103", null), 10,
				bd("20"), false, null);
		assertThat(failed(tighter, AT_100, null)).isEmpty();
		assertThat(failed(wider, AT_100, null)).containsExactly("STOP_TIGHTER");
	}

	/** Waiting: buy 10 once the price reaches 102, at 103 at most; stop 100, target 109; risk 30. */
	static PlanChange waitingForTrigger(String entry, String trigger, String stop, String target) {
		return new PlanChange(Side.LONG, EntryType.SL, false, prices("103", "102", "100", "109"),
				prices(entry, trigger, stop, target), 10, bd("30"), false, null);
	}

	@Test
	void aStopLossEntryMovesItsTriggerAndLimitTogether() {
		assertThat(failed(waitingForTrigger("102", "101", "99", null), AT_100, TICK_05)).isEmpty();
		assertThat(failed(waitingForTrigger(null, "100", null, null), AT_100, null)).contains("ENTRY_TRIGGER"); // it would fire now
		assertThat(failed(waitingForTrigger("101.5", null, null, null), AT_100, null)).containsExactly("ENTRY_TRIGGER"); // limit under trigger
		assertThat(failed(waitingForTrigger(null, null, "102", null), null, null)).contains("CHANGE_SHAPE"); // stop at the trigger
	}

	@Test
	void aTriggeredEntryMayStillLowerItsLimit() {
		Quote past = new Quote("NSE:INFY", bd("103.5"), NOW.minusSeconds(1));

		assertThat(failed(waitingForTrigger("102.5", null, null, null), past, null)).isEmpty();
	}

	static PlanPrices prices(String entry, String trigger, String stop, String target) {
		return new PlanPrices(bd(entry), bd(trigger), bd(stop), bd(target));
	}

	static BigDecimal bd(String value) {
		return value == null ? null : new BigDecimal(value);
	}
}
