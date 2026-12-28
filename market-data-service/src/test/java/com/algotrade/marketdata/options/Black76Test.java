package com.algotrade.marketdata.options;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

/** Black-76 prices, implied volatility and Greeks against known values and finite differences. */
class Black76Test {

	@Test
	void theNormalDistributionIsRight() {
		assertThat(Black76.cdf(0)).isCloseTo(0.5, within(1e-7));
		assertThat(Black76.cdf(1.96)).isCloseTo(0.9750021, within(1e-6));
		assertThat(Black76.cdf(-1)).isCloseTo(0.1586553, within(1e-6));
	}

	@Test
	void anAtTheMoneyPriceMatchesTheTextbook() {
		// F = K = 100, T = 1, r = 5 %, vol = 20 %: d1 = 0.1, d2 = -0.1
		double call = Black76.price(true, 100, 100, 1, 0.05, 0.2);
		double put = Black76.price(false, 100, 100, 1, 0.05, 0.2);
		assertThat(call).isCloseTo(7.5771, within(1e-3));
		assertThat(put).isCloseTo(call, within(1e-9)); // F = K: parity gives equal prices
	}

	@Test
	void callsAndPutsKeepPutCallParity() {
		double f = 24150;
		double k = 24000;
		double t = 7 / 365.0;
		double r = 0.065;
		double c = Black76.price(true, f, k, t, r, 0.14);
		double p = Black76.price(false, f, k, t, r, 0.14);
		assertThat(c - p).isCloseTo(Math.exp(-r * t) * (f - k), within(1e-6));
	}

	@Test
	void theVolatilityThatMadeAPriceIsFoundAgain() {
		for (double vol : new double[] { 0.05, 0.12, 0.3, 0.8, 2.0 }) {
			for (double k : new double[] { 21000, 24000, 27000 }) {
				for (boolean call : new boolean[] { true, false }) {
					double price = Black76.price(call, 24000, k, 30 / 365.0, 0.065, vol);
					double intrinsic = Math.exp(-0.065 * 30 / 365.0) * Math.max(0, call ? 24000 - k : k - 24000);
					if (price - intrinsic < 0.01) {
						continue; // (almost) no time value: nothing to tell volatilities apart by
					}
					Double iv = Black76.impliedVol(call, price, 24000, k, 30 / 365.0, 0.065);
					assertThat(iv).as("call=%s k=%s vol=%s", call, k, vol).isNotNull();
					assertThat(iv).isCloseTo(vol, within(1e-4));
				}
			}
		}
	}

	@Test
	void aPriceNoVolatilityCanGiveHasNoIv() {
		double t = 30 / 365.0;
		double r = 0.065;
		double intrinsic = Math.exp(-r * t) * (24000 - 23000);
		assertThat(Black76.impliedVol(true, intrinsic - 5, 24000, 23000, t, r)).isNull(); // below intrinsic
		assertThat(Black76.impliedVol(true, 24000, 24000, 23000, t, r)).isNull(); // above the forward
		assertThat(Black76.impliedVol(true, 0, 24000, 23000, t, r)).isNull();
		assertThat(Black76.impliedVol(true, 100, 24000, 23000, 0, r)).isNull(); // expired
	}

	@Test
	void greeksMatchFiniteDifferences() {
		double f = 24100;
		double k = 24000;
		double t = 10 / 365.0;
		double r = 0.065;
		double vol = 0.15;
		for (boolean call : new boolean[] { true, false }) {
			Black76.Greeks g = Black76.greeks(call, f, k, t, r, vol);
			// spot S = F e^(-rT): move the spot by moving the forward with it
			double s = f * Math.exp(-r * t);
			double ds = 1;
			double up = Black76.price(call, (s + ds) * Math.exp(r * t), k, t, r, vol);
			double down = Black76.price(call, (s - ds) * Math.exp(r * t), k, t, r, vol);
			double mid = Black76.price(call, f, k, t, r, vol);
			assertThat(g.delta()).isCloseTo((up - down) / (2 * ds), within(1e-4));
			assertThat(g.gamma()).isCloseTo((up - 2 * mid + down) / (ds * ds), within(1e-5));
			double volUp = Black76.price(call, f, k, t, r, vol + 0.0001);
			double volDown = Black76.price(call, f, k, t, r, vol - 0.0001);
			assertThat(g.vega()).isCloseTo((volUp - volDown) / 0.0002 / 100, within(1e-4));
			// theta: a day passes with the spot (not the forward) held
			double day = 1 / 365.0;
			double later = Black76.price(call, s * Math.exp(r * (t - day)), k, t - day, r, vol);
			assertThat(g.theta()).isCloseTo(later - mid, within(0.05 * Math.abs(g.theta()) + 1e-3));
		}
		assertThat(Black76.greeks(true, f, k, t, r, vol).delta()).isBetween(0.5, 1.0);
		assertThat(Black76.greeks(false, f, k, t, r, vol).delta()).isBetween(-0.5, 0.0);
	}
}
