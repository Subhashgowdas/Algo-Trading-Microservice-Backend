package com.algotrade.orderservice.discipline;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.support.DefaultRules;

/**
 * A strategy judged as one trade, on a ₹10,00,000 account with the seeded defaults (risk per trade ₹16,000, largest
 * position ₹1,60,000). One lot is 75 units.
 */
class StrategyChecksTest {

	private static final Instant NOW = Instant.parse("2026-12-17T05:00:00Z");
	private static final LocalDate EXPIRY = LocalDate.parse("2026-12-31");
	private static final TradingRules DEFAULTS = TradingRules.from(DefaultRules.forDerivatives()::get);
	private static final AccountState FRESH = new AccountState(bd("1000000"), bd("1000000"), 0, BigDecimal.ZERO, 0,
			BigDecimal.ZERO, BigDecimal.ZERO, 0, null, null);

	/** Sells the 24000 straddle's wings covered 200 away: receives 150 + 140 - 60 - 55 = 175 a unit. */
	private static final List<StrategyLeg> IRON_CONDOR = List.of(leg(Side.LONG, true, 24200, "60"),
			leg(Side.SHORT, true, 24000, "150"), leg(Side.SHORT, false, 24000, "140"), leg(Side.LONG, false, 23800, "55"));

	@Test
	void aSpreadsLargestLossIsItsWidthLessWhatItReceives() {
		StrategyRisk risk = StrategyRisk.of(IRON_CONDOR);

		assertThat(risk.premium()).isEqualByComparingTo("13125"); // 175 x 75
		assertThat(risk.maxLoss()).isEqualByComparingTo("1875"); // (200 - 175) x 75
	}

	@Test
	void optionsBoughtLoseTheirPremiumAtMost() {
		StrategyRisk risk = StrategyRisk.of(List.of(leg(Side.LONG, true, 24000, "150"), leg(Side.LONG, false, 24000, "140")));

		assertThat(risk.premium()).isEqualByComparingTo("-21750");
		assertThat(risk.maxLoss()).isEqualByComparingTo("21750");
	}

	@Test
	void aSaleIsCoveredOnlyByTheSameTypeInTheSameUnitsExpiringNoEarlier() {
		StrategyLeg sold = leg(Side.SHORT, true, 24000, "150");
		assertThat(StrategyRisk.of(List.of(sold)).defined()).isFalse();
		assertThat(StrategyRisk.of(List.of(sold, leg(Side.LONG, false, 24000, "140"))).defined()).isFalse();
		assertThat(StrategyRisk.of(List.of(sold, leg(Side.LONG, true, 24200, "60", 150, EXPIRY.minusDays(7)))).defined())
				.as("the cover expires first").isFalse();
		assertThat(StrategyRisk.of(List.of(sold, leg(Side.LONG, true, 24200, "60", 150, EXPIRY.plusDays(28)))).defined()).isTrue();
		assertThat(StrategyRisk.of(List.of(leg(Side.SHORT, true, 24200, "60", 150, EXPIRY), leg(Side.LONG, true, 24000, "150")))
				.defined()).as("a ratio spread sells more than it buys").isFalse();
	}

	@Test
	void aSoldPutCannotLoseMoreThanItsStrike() {
		// Below its cover the loss is the width; a lone sold put is not called limited, though the price stops at 0.
		assertThat(StrategyRisk.of(List.of(leg(Side.SHORT, false, 24000, "140"))).defined()).isFalse();
	}

	@Test
	void itIsApprovedOnTheMarginAndRiskOfAllItsLegsTogether() {
		StrategyDecision decision = decide(IRON_CONDOR, null, "52000", DEFAULTS, FRESH);

		assertThat(decision.approved()).as(failed(decision).toString()).isTrue();
		assertThat(decision.risk()).isEqualByComparingTo("1875");
		assertThat(decision.margin()).isEqualByComparingTo("52000");
		assertThat(decision.checks()).extracting(Check::code).doesNotContain("REWARD_TO_RISK");
	}

	@Test
	void itsStopLossIsItsRiskWhenThatIsLessThanItCanLose() {
		List<StrategyLeg> straddle = List.of(leg(Side.LONG, true, 24000, "150"), leg(Side.LONG, false, 24000, "140"));

		assertThat(failed(decide(straddle, null, "21750", DEFAULTS, FRESH))).contains("RISK_PER_TRADE");
		assertThat(decide(straddle, "5000", "21750", DEFAULTS, FRESH).risk()).isEqualByComparingTo("5000");
		assertThat(decide(IRON_CONDOR, "5000", "52000", DEFAULTS, FRESH).risk()).isEqualByComparingTo("1875");
	}

	@Test
	void anUncoveredSaleNeedsTheRuleThatAllowsItAndAStopLoss() {
		List<StrategyLeg> strangle = List.of(leg(Side.SHORT, true, 24200, "60"), leg(Side.SHORT, false, 23800, "55"));
		assertThat(failed(decide(strangle, "4000", "120000", rules("undefinedRisk", "false"), FRESH))).containsExactly("OPTION_COVER");

		TradingRules allowed = rules("undefinedRisk", "true");
		assertThat(failed(decide(strangle, null, "120000", allowed, FRESH))).containsExactly("PLAN_SHAPE");
		assertThat(decide(strangle, "4000", "120000", allowed, FRESH).approved()).isTrue();
	}

	@Test
	void marginThatIsNotKnownDecidesNothing() {
		StrategyDecision decision = DisciplineEngine.decide(request(IRON_CONDOR, null), DEFAULTS, FRESH,
				Margin.unknown("Zerodha's margin could not be read."), null, null, NOW);

		assertThat(decision.approved()).isFalse();
		assertThat(decision.margin()).isNull();
	}

	@Test
	void aLegWithoutAPriceOrNotInWholeLotsIsRefused() {
		StrategyLeg unpriced = new StrategyLeg("NFO:X", Side.LONG, true, bd("24000"), EXPIRY, 75, 75, null, null, null, Contract.PLAIN);
		assertThat(failed(decide(List.of(unpriced), null, "100", DEFAULTS, FRESH))).containsExactly("PRICE_AVAILABLE");

		assertThat(failed(decide(List.of(leg(Side.LONG, true, 24000, "20", 80, EXPIRY)), null, "1600", DEFAULTS, FRESH)))
				.containsExactly("QUANTITY");
	}

	@Test
	void itsContractValueIsAllItsLegsAndItsCapitalUsedIsTheirMarginTogether() {
		// (24,200 + 24,000 + 24,000 + 23,800) x 75 = ₹72,00,000, nine times the deployable capital: shown, not limited
		StrategyDecision decision = decide(IRON_CONDOR, null, "52000", DEFAULTS, FRESH);
		assertThat(decision.contractValue()).isEqualByComparingTo("7200000");
		assertThat(decision.approved()).as(failed(decision).toString()).isTrue();

		assertThat(failed(decide(IRON_CONDOR, null, "52000", rules("maxCapitalUtilization", "6"), FRESH)))
				.containsExactly("CAPITAL_UTILIZATION");
	}

	@Test
	void pricesThatStoppedAreOneFailureNamingTheLegs() {
		List<Check> wrong = later(new MarketSession(true, NOW.plusSeconds(7200), false)).checks().stream()
				.filter(check -> !check.passed()).toList();

		assertThat(wrong).singleElement().satisfies(check -> {
			assertThat(check.code()).isEqualTo("PRICE_FRESH");
			assertThat(check.message()).contains("24200CE", "23800PE").doesNotContain("NFO:");
		});
	}

	@Test
	void aClosedMarketIsSaidOnceAndOnPaperItFillsAtTheLastPrice() {
		Instant opens = Instant.parse("2026-12-28T03:45:00Z");

		assertThat(failed(later(new MarketSession(false, opens, false)))).containsExactly("MARKET_OPEN");
		assertThat(later(new MarketSession(false, opens, false)).checks()).filteredOn(check -> !check.passed())
				.extracting(Check::message).singleElement().asString().contains("Mon 28 Dec, 09:15");
		assertThat(later(new MarketSession(false, opens, true)).approved()).isTrue();
	}

	@Test
	void theKillSwitchStopsItToo() {
		assertThat(failed(decide(IRON_CONDOR, null, "52000", DEFAULTS, FRESH.withKillSwitch("two losses"))))
				.containsExactly("KILL_SWITCH");
	}

	// ---------------------------------------------------------------- helpers

	private static StrategyDecision decide(List<StrategyLeg> legs, String stopLoss, String margin, TradingRules rules,
			AccountState state) {
		return DisciplineEngine.decide(request(legs, stopLoss), rules, state, Margin.of(bd(margin), "Zerodha's margin"), null, null, NOW);
	}

	private static StrategyDecision later(MarketSession market) {
		return DisciplineEngine.decide(request(IRON_CONDOR, null), DEFAULTS, FRESH, Margin.of(bd("52000"), "Zerodha's margin"),
				null, market, NOW.plusSeconds(3600));
	}

	private static StrategyRequest request(List<StrategyLeg> legs, String stopLoss) {
		return new StrategyRequest("NIFTY", legs, Product.NRML, stopLoss == null ? null : bd(stopLoss), null);
	}

	private static TradingRules rules(String endOfKey, String value) {
		Map<String, String> values = new HashMap<>(DefaultRules.forDerivatives());
		String key = values.keySet().stream().filter(k -> k.contains(endOfKey)).findFirst().orElseThrow();
		values.put(key, value);
		return TradingRules.from(values::get);
	}

	private static StrategyLeg leg(Side side, boolean call, int strike, String price) {
		return leg(side, call, strike, price, 75, EXPIRY);
	}

	private static StrategyLeg leg(Side side, boolean call, int strike, String price, int quantity, LocalDate expiry) {
		String name = "NFO:NIFTY" + expiry + strike + (call ? "CE" : "PE");
		return new StrategyLeg(name, side, call, BigDecimal.valueOf(strike), expiry, quantity, 75, bd(price),
				new Quote(name, bd(price), NOW.minusSeconds(1)), null, Contract.PLAIN);
	}

	private static List<String> failed(StrategyDecision decision) {
		return decision.checks().stream().filter(check -> !check.passed()).map(Check::code).toList();
	}

	private static BigDecimal bd(String value) {
		return new BigDecimal(value);
	}
}
