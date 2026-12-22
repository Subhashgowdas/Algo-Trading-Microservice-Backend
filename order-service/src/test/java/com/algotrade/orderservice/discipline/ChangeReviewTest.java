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

	/** Waiting: buy 10 at a 99 limit, stop 97, target 105; risk 20, ₹990 set aside. */
	static PlanChange waiting(String entry, String stop, String target) {
		return new PlanChange(Side.LONG, EntryType.LIMIT, false, bd("99"), null, bd("97"), bd("105"), 10, bd("20"),
				bd("990"), bd(entry), bd(stop), bd(target));
	}

	/** Open: bought 10 at 100, stop 98, target 104; risk 20. */
	static PlanChange open(String stop, String target) {
		return new PlanChange(Side.LONG, EntryType.MARKET, true, null, bd("100"), bd("98"), bd("104"), 10, bd("20"),
				bd("1000"), null, bd(stop), bd(target));
	}

	static List<String> failed(PlanChange change, Quote quote, Listing listing) {
		return DisciplineEngine.reviewChange(change, RULES, quote, listing, NOW).stream().filter(c -> !c.passed())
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
		assertThat(failed(waiting("97", "95.5", "105"), AT_100, null)).contains("PRICE_BAND");
	}

	@Test
	void aWaitingGttEntryMayMoveFarFromThePrice() {
		PlanChange gtt = new PlanChange(Side.LONG, EntryType.LIMIT, false, bd("99"), null, bd("97"), bd("105"), 10,
				bd("20"), bd("990"), bd("90"), bd("88.5"), bd("96"), true);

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
		PlanChange tighter = new PlanChange(Side.SHORT, EntryType.MARKET, true, null, bd("100"), bd("102"), bd("96"), 10,
				bd("20"), bd("1000"), null, bd("101"), null);
		PlanChange wider = new PlanChange(Side.SHORT, EntryType.MARKET, true, null, bd("100"), bd("102"), bd("96"), 10,
				bd("20"), bd("1000"), null, bd("103"), null);
		assertThat(failed(tighter, AT_100, null)).isEmpty();
		assertThat(failed(wider, AT_100, null)).containsExactly("STOP_TIGHTER");
	}

	static BigDecimal bd(String value) {
		return value == null ? null : new BigDecimal(value);
	}
}
