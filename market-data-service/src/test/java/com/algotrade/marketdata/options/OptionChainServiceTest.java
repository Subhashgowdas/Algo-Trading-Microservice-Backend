package com.algotrade.marketdata.options;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentIndex;
import com.algotrade.marketdata.kite.KiteFeed;
import com.algotrade.marketdata.options.OptionChainService.Chain;
import com.algotrade.marketdata.options.OptionChainService.Row;
import com.algotrade.marketdata.ticker.Quotes;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.Tick.Depth;

/**
 * The chain from prices made at a known volatility: the forward from parity, the IV found again,
 * Greeks, ATM, PCR and max pain.
 */
class OptionChainServiceTest {

	static final double R = 0.065;
	static final double VOL = 0.13;
	static final LocalDate EXPIRY = LocalDate.of(2026, 12, 31);

	final TestClock clock = new TestClock("2026-12-23T10:00:00");
	final InstrumentIndex index = Csv.index(clock);
	final Quotes quotes = mock(Quotes.class);
	final Map<String, Long> previous = new HashMap<>();
	final OptionChainService chains = new OptionChainService(KiteFeed.BROKER, index, quotes, new MarketDataProperties.Options(R, 2, 50,
			Map.of("NIFTY", "NSE:NIFTY 50"), Map.of("NFO", LocalTime.of(15, 30), "MCX", LocalTime.of(23, 30)), Map.of(),
			Duration.ofMinutes(3), Duration.ofMinutes(1)), Mode.FULL, clock, (userId, names) -> previous);

	@Test
	void theChainIsPricedOnTheParityForwardAndTheVolatilityIsFoundAgain() {
		double spot = 24110;
		double t = Duration.between(clock.instant(), EXPIRY.atTime(15, 30).atZone(TestClock.IST).toInstant()).toSeconds()
				/ (365 * 24 * 3600.0);
		double forward = spot * Math.exp(R * t) + 12; // the market's carry differs a little from the rate
		Map<Long, Tick> ticks = market(forward, t, spot);
		when(quotes.read(eq(1L), anyCollection(), any())).thenCallRealMethod();
		when(quotes.read(eq(1L), anyCollection(), eq(Mode.QUOTE), any())).thenAnswer(inv -> pick(ticks, inv.getArgument(1)));
		when(quotes.read(eq(1L), anyCollection(), eq(Mode.FULL), any())).thenAnswer(inv -> pick(ticks, inv.getArgument(1)));

		Chain chain = chains.chain(1, "nfo", "nifty", null, 2);
		assertThat(chain.expiry()).isEqualTo(EXPIRY); // nearest by default
		assertThat(chain.spotInstrument()).isEqualTo("NSE:NIFTY 50");
		assertThat(chain.spot()).isEqualByComparingTo("24110");
		assertThat(chain.atmStrike()).isEqualByComparingTo("24100");
		assertThat(chain.forward().doubleValue()).isCloseTo(forward, within(0.05));
		assertThat(chain.lotSize()).isEqualTo(75);
		assertThat(chain.daysToExpiry()).isCloseTo(8.229, within(0.001));
		assertThat(chain.rows()).extracting(Row::strike).extracting(BigDecimal::intValue)
				.containsExactly(23900, 24000, 24100, 24200, 24300);
		assertThat(chain.rows()).filteredOn(Row::atm).singleElement().extracting(Row::strike)
				.isEqualTo(new BigDecimal("24100"));
		for (Row row : chain.rows()) {
			assertThat(row.call().iv()).as("call %s", row.strike()).isCloseTo(VOL * 100, within(0.02));
			assertThat(row.put().iv()).as("put %s", row.strike()).isCloseTo(VOL * 100, within(0.02));
			assertThat(row.call().delta()).isBetween(0.0, 1.0);
			assertThat(row.put().delta()).isBetween(-1.0, 0.0);
			assertThat(row.call().delta() - row.put().delta()).isCloseTo(1.0, within(1e-3));
			assertThat(row.call().gamma()).isEqualTo(row.put().gamma());
			assertThat(row.call().theta()).isNegative();
			assertThat(row.call().instrument()).startsWith("NFO:NIFTY26D31").endsWith("CE");
		}
		assertThat(chain.notes()).isEmpty();
	}

	@Test
	void openInterestGivesThePutCallRatioAndMaxPain() {
		Map<Long, Tick> ticks = market(24150, 8 / 365.0, 24100);
		// writers pay least at 24000: big call OI above it, big put OI below it
		oi(ticks, "NFO:NIFTY26D3124200CE", 900_000);
		oi(ticks, "NFO:NIFTY26D3124300CE", 900_000);
		oi(ticks, "NFO:NIFTY26D3123900PE", 1_200_000);
		oi(ticks, "NFO:NIFTY26D3124000PE", 300_000);
		Chain chain = chains.build(chains.window(1, "NFO", "NIFTY", EXPIRY, 2, new BigDecimal("24100")), ticks);
		assertThat(chain.callOi()).isEqualTo(1_800_000 + 3 * 10_000);
		assertThat(chain.putOi()).isEqualTo(1_500_000 + 3 * 10_000);
		assertThat(chain.pcr()).isCloseTo(0.84, within(0.01));
		assertThat(chain.maxPain()).isEqualByComparingTo("24100");
	}

	@Test
	void theDaysOiChangeIsTodaysOiLessTheLastClose() {
		Map<Long, Tick> ticks = market(24150, 8 / 365.0, 24100);
		oi(ticks, "NFO:NIFTY26D3124200CE", 900_000);
		oi(ticks, "NFO:NIFTY26D3123900PE", 1_200_000);
		var w = chains.window(1, "NFO", "NIFTY", EXPIRY, 2, new BigDecimal("24100"));
		w.legs().forEach(l -> previous.put(l.instrument(), 10_000L));
		previous.put("NFO:NIFTY26D3124200CE", 600_000L);

		Chain chain = chains.build(1, w, ticks);
		Row r24200 = chain.rows().stream().filter(r -> r.strike().intValue() == 24200).findFirst().orElseThrow();
		assertThat(r24200.call().previousOi()).isEqualTo(600_000);
		assertThat(r24200.call().oiChange()).isEqualTo(300_000);
		assertThat(r24200.put().oiChange()).isZero();
		assertThat(chain.callOiChange()).isEqualTo(300_000);
		assertThat(chain.putOiChange()).isEqualTo(1_190_000);

		previous.remove("NFO:NIFTY26D3123900PE");
		Chain partly = chains.build(1, w, ticks);
		assertThat(partly.putOiChange()).isNull();
		assertThat(partly.callOiChange()).isEqualTo(300_000);
		assertThat(chains.build(w, ticks).rows()).allSatisfy(r -> assertThat(r.call().oiChange()).isNull());
	}

	@Test
	void theWindowIsCentredOnTheMoneyAndKeepsToTheListedStrikes() {
		var w = chains.window(1, "NFO", "NIFTY", EXPIRY, 1, new BigDecimal("23930"));
		assertThat(w.atm()).isEqualByComparingTo("23900");
		assertThat(w.legs()).extracting(Instrument::strike).extracting(BigDecimal::intValue)
				.containsExactly(23900, 23900, 24000, 24000);
		var wide = chains.window(1, "NFO", "NIFTY", EXPIRY, 40, new BigDecimal("24100"));
		assertThat(wide.legs()).hasSize(10);
	}

	@Test
	void commodityOptionsArePricedOnTheirFuture() {
		Instrument fut = index.require(1, "MCX:CRUDEOIL27JANFUT");
		var w = chains.window(1, "MCX", "CRUDEOIL", LocalDate.of(2027, 1, 15), 5, new BigDecimal("6000"));
		assertThat(w.spot()).isEqualTo(fut);
		Map<Long, Tick> ticks = new HashMap<>();
		ticks.put(fut.token(), tick(fut.token(), 6050, null, null, null));
		double t = 23.56 / 365.0;
		for (Instrument leg : w.legs()) {
			double p = Black76.price(leg.isCall(), 6050, 6000, t, R, 0.35);
			ticks.put(leg.token(), tick(leg.token(), p, null, null, null));
		}
		Chain chain = chains.build(w, ticks);
		assertThat(chain.forward()).isEqualByComparingTo("6050");
		assertThat(chain.contractSize()).isEqualTo(w.legs().getFirst().contractSize());
		assertThat(chain.rows().getFirst().call().iv()).isCloseTo(35, within(0.3));
	}

	@Test
	void withoutPricesTheChainSaysWhyInsteadOfGuessing() {
		var w = chains.window(1, "NFO", "NIFTY", EXPIRY, 1, null);
		Chain chain = chains.build(w, Map.of());
		assertThat(chain.spot()).isNull();
		assertThat(chain.forward()).isNull();
		assertThat(chain.rows()).allSatisfy(r -> {
			assertThat(r.call().lastPrice()).isNull();
			assertThat(r.call().iv()).isNull();
		});
		assertThat(chain.notes()).anyMatch(n -> n.contains("No price for NSE:NIFTY 50"));
		assertThat(chain.pcr()).isNull();
		assertThatThrownBy(() -> chains.chain(1, "NSE", "NIFTY", null, 2)).isInstanceOf(MarketDataException.class)
				.hasMessageContaining("Options are on NFO, BFO, MCX, CDS or BCD");
		assertThatThrownBy(() -> chains.chain(1, "NFO", "NIFTY", null, 51)).hasMessageContaining("strikes is 1 to 50");
	}

	@Test
	void onTheLastMinuteThereAreNoGreeks() {
		clock.set("2026-12-31T15:29:30");
		Map<Long, Tick> ticks = market(24100, 1e-6, 24100);
		Chain chain = chains.build(chains.window(1, "NFO", "NIFTY", EXPIRY, 1, new BigDecimal("24100")), ticks);
		assertThat(chain.rows()).allSatisfy(r -> assertThat(r.call().iv()).isNull());
		assertThat(chain.notes()).anyMatch(n -> n.contains("no IV or Greeks"));
	}

	// ---------------------------------------------------------------- market

	/** The spot and every NIFTY leg priced at VOL on {@code forward}, quoted 0.05 either side, OI 10,000. */
	private Map<Long, Tick> market(double forward, double t, double spot) {
		Map<Long, Tick> ticks = new HashMap<>();
		Instrument index50 = index.require(1, "NSE:NIFTY 50");
		ticks.put(index50.token(), tick(index50.token(), spot, null, null, null));
		for (Instrument leg : index.options(1, "NFO", "NIFTY", EXPIRY)) {
			double p = Black76.price(leg.isCall(), forward, leg.strike().doubleValue(), t, R, VOL);
			ticks.put(leg.token(), tick(leg.token(), p, p - 0.05, p + 0.05, 10_000L));
		}
		return ticks;
	}

	private void oi(Map<Long, Tick> ticks, String name, long oi) {
		Instrument i = index.require(1, name);
		Tick t = ticks.get(i.token());
		ticks.put(i.token(), new Tick(t.token(), t.lastPrice(), null, null, null, null, null, null, null, null, t.close(),
				null, oi, null, null, null, t.bids(), t.asks(), Mode.FULL, Tick.STREAM, t.receivedAt()));
	}

	private Tick tick(long token, double last, Double bid, Double ask, Long oi) {
		BigDecimal price = BigDecimal.valueOf(last).setScale(4, RoundingMode.HALF_UP);
		List<Depth> bids = bid == null ? null : List.of(new Depth(BigDecimal.valueOf(bid).setScale(4, RoundingMode.HALF_UP), 75, 1));
		List<Depth> asks = ask == null ? null : List.of(new Depth(BigDecimal.valueOf(ask).setScale(4, RoundingMode.HALF_UP), 75, 1));
		return new Tick(token, price, null, null, 1000L, null, null, null, null, null, price, null, oi, null, null,
				clock.instant(), bids, asks, Mode.FULL, Tick.STREAM, clock.instant());
	}

	private static Map<Long, Tick> pick(Map<Long, Tick> ticks, java.util.Collection<Instrument> wanted) {
		Map<Long, Tick> out = new HashMap<>();
		wanted.forEach(i -> {
			Tick t = ticks.get(i.token());
			if (t != null) {
				out.put(i.token(), t);
			}
		});
		return out;
	}
}
