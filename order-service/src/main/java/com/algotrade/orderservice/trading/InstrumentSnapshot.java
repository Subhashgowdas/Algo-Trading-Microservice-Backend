package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Optional;

import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;

/**
 * A future's or option's details as its broker's list gave them when the plan was made, kept on the plan.
 * Its expiry is settled from these alone: never from the broker's list of the day, which drops a contract
 * once it has expired. Shares have none.
 *
 * @param broker         whose list it was taken from (paper: its price feed's)
 * @param takenAt        when it was taken
 * @param underlying     what it is on (NIFTY, INFY), as the list names it; may be null
 * @param instrumentType CE, PE or FUT
 * @param expiry         its expiry day
 * @param strike         an option's strike; null for a future
 * @param lotSize        units in a lot then
 * @param settlement     how it settles; null when the list gives no rule (MCX contracts: settled by hand)
 * @param settlementSpot the NSE or BSE instrument whose close it settles on (NSE:NIFTY 50, NSE:INFY); null
 *                       when no such price settles it (currency and commodity contracts: settled by hand)
 */
public record InstrumentSnapshot(String broker, Instant takenAt, String underlying, String instrumentType,
		LocalDate expiry, BigDecimal strike, int lotSize, SettlementType settlement, String settlementSpot) {

	public static final String CALL = "CE";
	public static final String PUT = "PE";
	public static final String FUTURE = "FUT";

	public InstrumentSnapshot {
		if (broker == null || broker.isBlank() || takenAt == null) {
			throw new IllegalArgumentException("A snapshot names the broker whose list it is from, and when");
		}
		if (expiry == null) {
			throw new IllegalArgumentException("A future or option has an expiry");
		}
		broker = broker.trim().toUpperCase(Locale.ROOT);
		underlying = blankToNull(underlying);
		instrumentType = blankToNull(instrumentType);
		settlementSpot = blankToNull(settlementSpot);
		if (!CALL.equals(instrumentType) && !PUT.equals(instrumentType) && !FUTURE.equals(instrumentType)) {
			throw new IllegalArgumentException("A contract is CE, PE or FUT, not " + instrumentType);
		}
		boolean option = !FUTURE.equals(instrumentType);
		if (option && (strike == null || strike.signum() <= 0)) {
			throw new IllegalArgumentException("An option has a strike");
		}
		if (!option) {
			strike = null;
		}
		lotSize = Math.max(1, lotSize);
	}

	/**
	 * The snapshot of a future or option as {@code broker}'s list gives it; empty for shares and indices, or an
	 * item whose terms are not complete (no expiry, an option without a strike).
	 */
	public static Optional<InstrumentSnapshot> of(InstrumentView view, String broker, Instant now) {
		if (view == null || view.expiry() == null || broker == null || broker.isBlank()) {
			return Optional.empty();
		}
		String type = blankToNull(view.instrumentType());
		boolean option = CALL.equals(type) || PUT.equals(type);
		if (!option && !FUTURE.equals(type) || option && (view.strike() == null || view.strike().signum() <= 0)) {
			return Optional.empty();
		}
		SettlementType settlement = SettlementType.parse(view.settlement());
		return Optional.of(new InstrumentSnapshot(broker, now, view.name(), type, view.expiry(), view.strike(),
				view.lotSize(), settlement, settlement == null ? null : view.settlementSpot()));
	}

	public boolean isOption() {
		return !FUTURE.equals(instrumentType);
	}

	/** Settled by delivering the underlying (a stock contract). */
	public boolean physical() {
		return settlement == SettlementType.PHYSICAL;
	}

	/**
	 * What one unit is worth when it settles at {@code settle}: an option its intrinsic value (a call
	 * {@code settle - strike}, a put {@code strike - settle}, never below 0), a future the price itself.
	 */
	public BigDecimal valueAt(BigDecimal settle) {
		if (!isOption()) {
			return settle;
		}
		BigDecimal inTheMoney = CALL.equals(instrumentType) ? settle.subtract(strike) : strike.subtract(settle);
		return inTheMoney.max(BigDecimal.ZERO);
	}

	private static String blankToNull(String text) {
		return text == null || text.isBlank() ? null : text.trim().toUpperCase(Locale.ROOT);
	}
}
