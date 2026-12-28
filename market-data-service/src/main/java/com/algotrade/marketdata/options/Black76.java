package com.algotrade.marketdata.options;

import java.time.Duration;
import java.time.Instant;

/**
 * European option prices, implied volatility and Greeks on a forward price (Black-76). The forward
 * F stands for the underlying including carry and dividends; S = F·e^(−rT) is the matching spot, so
 * delta, gamma and theta read as the usual spot Greeks:
 * <pre>
 * d1 = (ln(F/K) + σ²T/2) / (σ√T),  d2 = d1 − σ√T
 * call = e^(−rT)·(F·N(d1) − K·N(d2)),  put = e^(−rT)·(K·N(−d2) − F·N(−d1))
 * delta: N(d1) (call), N(d1) − 1 (put);  gamma = n(d1) / (S·σ·√T)
 * vega (per 1 vol point) = S·n(d1)·√T / 100
 * theta (per calendar day) = (−S·n(d1)·σ / (2√T) ∓ r·K·e^(−rT)·N(±d2)) / 365
 * rho (per 1 % rate) = ±K·T·e^(−rT)·N(±d2) / 100
 * </pre>
 * T is in years of 365 days.
 */
public final class Black76 {

	/** IV is searched in [MIN_VOL, MAX_VOL]: 0.01 % to 500 %. */
	static final double MIN_VOL = 1e-4;
	static final double MAX_VOL = 5.0;
	private static final double YEAR_SECONDS = 365 * 24 * 3600.0;

	public record Greeks(double delta, double gamma, double theta, double vega, double rho) {}

	private Black76() {}

	public static double price(boolean call, double f, double k, double t, double r, double vol) {
		double df = Math.exp(-r * t);
		if (vol <= 0 || t <= 0) {
			return df * Math.max(0, call ? f - k : k - f);
		}
		double sd = vol * Math.sqrt(t);
		double d1 = (Math.log(f / k) + sd * sd / 2) / sd;
		double d2 = d1 - sd;
		return call ? df * (f * cdf(d1) - k * cdf(d2)) : df * (k * cdf(-d2) - f * cdf(-d1));
	}

	/**
	 * The volatility at which the model gives {@code price}; null when no volatility can (a price at
	 * or below the discounted intrinsic value, or above the forward's).
	 */
	public static Double impliedVol(boolean call, double price, double f, double k, double t, double r) {
		if (!(price > 0) || !(f > 0) || !(k > 0) || !(t > 0)) {
			return null;
		}
		double df = Math.exp(-r * t);
		double lower = df * Math.max(0, call ? f - k : k - f);
		double upper = df * (call ? f : k);
		if (price <= lower + 1e-9 || price >= upper) {
			return null;
		}
		double lo = MIN_VOL;
		double hi = MAX_VOL;
		if (price(call, f, k, t, r, hi) < price) {
			return null;
		}
		double vol = 0.3;
		for (int i = 0; i < 100; i++) {
			double p = price(call, f, k, t, r, vol);
			double diff = p - price;
			if (Math.abs(diff) < 1e-7) {
				return vol;
			}
			if (diff > 0) {
				hi = vol;
			} else {
				lo = vol;
			}
			double vega = vegaRaw(f, k, t, r, vol);
			double next = vega > 1e-10 ? vol - diff / vega : Double.NaN;
			vol = next > lo && next < hi ? next : (lo + hi) / 2; // Newton inside the bracket, else bisect
		}
		return vol;
	}

	/**
	 * The volatility at which the call and the put of one strike both trade: their difference gives the forward
	 * (put-call parity), so no other price is needed.
	 */
	public static Double impliedVol(double call, double put, double k, double t, double r) {
		return impliedVol(true, call, k + (call - put) * Math.exp(r * t), k, t, r);
	}

	/** T for a contract that ends at {@code to}; zero or less once it has. */
	static double years(Instant from, Instant to) {
		return Duration.between(from, to).toSeconds() / YEAR_SECONDS;
	}

	public static Greeks greeks(boolean call, double f, double k, double t, double r, double vol) {
		double sqrtT = Math.sqrt(t);
		double sd = vol * sqrtT;
		double d1 = (Math.log(f / k) + sd * sd / 2) / sd;
		double d2 = d1 - sd;
		double df = Math.exp(-r * t);
		double s = f * df;
		double pdf = pdf(d1);
		double delta = call ? cdf(d1) : cdf(d1) - 1;
		double gamma = pdf / (s * sd);
		double vega = s * pdf * sqrtT / 100;
		double decay = -s * pdf * vol / (2 * sqrtT);
		double theta = (call ? decay - r * k * df * cdf(d2) : decay + r * k * df * cdf(-d2)) / 365;
		double rho = (call ? k * t * df * cdf(d2) : -k * t * df * cdf(-d2)) / 100;
		return new Greeks(delta, gamma, theta, vega, rho);
	}

	/** d(price)/d(vol), per unit of vol. */
	private static double vegaRaw(double f, double k, double t, double r, double vol) {
		double sd = vol * Math.sqrt(t);
		double d1 = (Math.log(f / k) + sd * sd / 2) / sd;
		return Math.exp(-r * t) * f * pdf(d1) * Math.sqrt(t);
	}

	/** Standard normal density. */
	static double pdf(double x) {
		return Math.exp(-x * x / 2) / Math.sqrt(2 * Math.PI);
	}

	/** Standard normal distribution, through erfc (Numerical Recipes, relative error under 1.2e-7). */
	static double cdf(double x) {
		return 0.5 * erfc(-x / Math.sqrt(2));
	}

	private static double erfc(double x) {
		double z = Math.abs(x);
		double t = 1 / (1 + 0.5 * z);
		double ans = t * Math.exp(-z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418
				+ t * (-0.18628806 + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587
						+ t * (-0.82215223 + t * 0.17087277)))))))));
		return x >= 0 ? ans : 2 - ans;
	}
}
