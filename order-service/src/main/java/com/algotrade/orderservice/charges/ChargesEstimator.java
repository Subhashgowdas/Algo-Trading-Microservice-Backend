package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.charges.ChargeRate.Component;
import com.algotrade.orderservice.charges.ChargesCalculator.Breakdown;
import com.algotrade.orderservice.contracts.ContractSpecs;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentService;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/**
 * What a round trip would cost, before it is placed. The rates and the calculator are the ones a fill
 * is recorded with ({@link ChargesService}), so the estimate and the contract note agree:
 * <ul>
 *   <li>the entry is charged on its side, the exit on the other, both with the rates in force now;
 *       paper uses the rates of its price feed broker;</li>
 *   <li>every value counts the contract multiplier (MCX, CDS, BCD: price x quantity x multiplier);</li>
 *   <li>delivery (CNC, MTF) bought and sold the same day is charged as intraday on both legs, with no
 *       DP; held overnight, the leg that sells pays DP;</li>
 *   <li>an NFO or BFO option held to expiry ({@code settle}: the underlying's settlement price) has no exit
 *       trade: bought and in the money, it is exercised and pays the {@link Segment#OPT_EXERCISE} charges
 *       (STT on the intrinsic value); sold, it pays nothing more; out of the money it expires worthless;</li>
 *   <li>breakeven is the exit price (at expiry: the settlement price) where the move pays every charge of
 *       both legs; the exit's charges depend on it, so it is solved, not guessed.</li>
 * </ul>
 * Not included: MTF interest, and an order split into several fills (brokerage is per order, so each
 * extra fill can add a flat fee).
 */
@Service
public class ChargesEstimator {

	/**
	 * The legs and what they make together. P&amp;L is null when neither an exit nor a settlement price was
	 * given. At expiry {@code exit} is the exercise (or nothing), {@code intrinsic} the value per unit it
	 * settles at, and {@code breakeven} a settlement price.
	 */
	public record Estimate(String broker, String ratesBroker, String instrument, Segment segment, Product product,
			OrderSide side, int quantity, BigDecimal multiplier, BigDecimal entryPrice, BigDecimal exitPrice,
			boolean sameDay, boolean atExpiry, BigDecimal settlePrice, BigDecimal intrinsic, Breakdown entry,
			Breakdown exit, BigDecimal total, BigDecimal breakeven, BigDecimal breakevenPoints, BigDecimal grossPnl,
			BigDecimal netPnl, List<String> notes) {}

	/**
	 * The questions: {@code side} is the entry's; a null product is CNC on NSE or BSE, NRML elsewhere;
	 * {@code settlePrice} (options on NFO or BFO only): held to expiry, settled at this underlying price.
	 */
	public record Request(String broker, String instrument, Product product, OrderSide side, int quantity,
			BigDecimal entryPrice, BigDecimal exitPrice, boolean sameDay, BigDecimal settlePrice) {

		public Request(String broker, String instrument, Product product, OrderSide side, int quantity,
				BigDecimal entryPrice, BigDecimal exitPrice, boolean sameDay) {
			this(broker, instrument, product, side, quantity, entryPrice, exitPrice, sameDay, null);
		}
	}

	private static final int SOLVE_STEPS = 8;

	private final ChargeRateBook rates;
	private final BrokerRegistry brokers;
	private final ContractSpecs contracts;
	private final InstrumentService instruments;
	private final Clock clock;

	public ChargesEstimator(ChargeRateBook rates, BrokerRegistry brokers, ContractSpecs contracts,
			InstrumentService instruments, Clock clock) {
		this.rates = rates;
		this.brokers = brokers;
		this.contracts = contracts;
		this.instruments = instruments;
		this.clock = clock;
	}

	public Estimate estimate(Request q) {
		if (q.broker() == null || q.broker().isBlank()) {
			throw new TradingException(TradingError.INVALID_REQUEST, "Name the broker: PAPER or a live broker such as ZERODHA.");
		}
		if (q.side() == null) {
			throw new TradingException(TradingError.INVALID_REQUEST, "Name the entry side: BUY or SELL.");
		}
		if (q.quantity() < 1) {
			throw new TradingException(TradingError.INVALID_REQUEST, "The quantity must be at least 1.");
		}
		if (q.entryPrice() == null || q.entryPrice().signum() <= 0 || q.exitPrice() != null && q.exitPrice().signum() <= 0
				|| q.settlePrice() != null && q.settlePrice().signum() <= 0) {
			throw new TradingException(TradingError.INVALID_REQUEST, "Prices must be above zero.");
		}
		String broker = q.broker().trim().toUpperCase(Locale.ROOT);
		String instrument = q.instrument() == null ? "" : q.instrument().trim().toUpperCase(Locale.ROOT);
		String exchange = Segment.exchangeOf(instrument);
		boolean equity = Exchange.find(exchange).map(Exchange::isEquity).orElse(false);
		Product product = q.product() != null ? q.product() : equity ? Product.CNC : Product.NRML;
		if (!equity && (product == Product.CNC || product == Product.MTF)) {
			throw new TradingException(TradingError.INVALID_REQUEST, product + " is for shares on NSE or BSE.");
		}
		Segment segment = Segment.of(instrument, product);
		if (segment == null) {
			throw new TradingException(TradingError.INVALID_REQUEST,
					"No charge segment for " + instrument + ": give EXCHANGE:SYMBOL, a share, a future or an option.");
		}
		boolean atExpiry = q.settlePrice() != null;
		if (atExpiry && segment != Segment.OPT) {
			throw new TradingException(TradingError.INVALID_REQUEST, "settle is for an NFO or BFO option held to expiry.");
		}
		if (atExpiry && q.exitPrice() != null) {
			throw new TradingException(TradingError.INVALID_REQUEST, "Give exit (closed before expiry) or settle (held to"
					+ " expiry), not both.");
		}
		String ratesBroker = brokers.marketCode(broker);
		if (ratesBroker == null) {
			throw new TradingException(TradingError.NO_CHARGE_RATES,
					"Paper has no price feed broker (app.paper.price-feed), so no rates price its trades.");
		}
		Contract contract = contracts.contract(broker, instrument);
		if (contract.problem() != null) {
			throw new TradingException(TradingError.NO_MULTIPLIER, contract.problem());
		}
		BigDecimal units = contract.units();

		boolean delivery = segment == Segment.EQ_DELIVERY;
		boolean sameDay = delivery ? q.sameDay() : segment == Segment.EQ_INTRADAY;
		Segment charged = delivery && sameDay ? Segment.EQ_INTRADAY : segment;
		OrderSide exitSide = q.side() == OrderSide.BUY ? OrderSide.SELL : OrderSide.BUY;
		Instant now = clock.instant();
		Map<Component, ChargeRate> entryRates = rates(ratesBroker, charged, now, q.side(), exchange);
		if (entryRates.isEmpty()) {
			throw noRates(ratesBroker, charged);
		}
		boolean entryDp = delivery && !sameDay && q.side() == OrderSide.SELL;
		int quantity = q.quantity();
		Breakdown entry = ChargesCalculator.calculate(entryRates, quantity, q.entryPrice(), entryDp, units);
		List<String> notes = new ArrayList<>();

		Breakdown exit;
		BigDecimal breakeven;
		BigDecimal breakevenPoints;
		BigDecimal gross = null;
		BigDecimal intrinsic = null;
		if (atExpiry) {
			Option option = option(ratesBroker, instrument);
			boolean longSide = q.side() == OrderSide.BUY;
			Map<Component, ChargeRate> exerciseRates = longSide
					? rates(ratesBroker, Segment.OPT_EXERCISE, now, OrderSide.BUY, exchange) : Map.of();
			if (longSide && exerciseRates.isEmpty()) {
				throw noRates(ratesBroker, Segment.OPT_EXERCISE);
			}
			intrinsic = option.intrinsic(q.settlePrice());
			exit = intrinsic.signum() > 0 ? ChargesCalculator.calculate(exerciseRates, quantity, intrinsic, false, units)
					: Breakdown.NONE;
			BigDecimal move = longSide ? intrinsic.subtract(q.entryPrice()) : q.entryPrice().subtract(intrinsic);
			gross = money(move.multiply(BigDecimal.valueOf(quantity)).multiply(units));
			BigDecimal breakevenIntrinsic = solve(entry.total(), exerciseRates, quantity, units, q.entryPrice(),
					longSide ? OrderSide.BUY : OrderSide.SELL, false);
			breakeven = option.settleFor(breakevenIntrinsic, longSide);
			breakevenPoints = breakevenIntrinsic.subtract(q.entryPrice()).abs();
			notes.add(intrinsic.signum() == 0 ? "Out of the money at " + q.settlePrice().toPlainString()
					+ ": it expires worthless, nothing more is charged."
					: longSide ? "Held to expiry and exercised: STT on the intrinsic value " + intrinsic.toPlainString()
							+ " a unit, no exit trade."
							: "Sold and exercised against: no more STT (it was paid on the sale).");
			notes.add("Breakeven is the underlying's settlement price.");
		} else {
			Map<Component, ChargeRate> exitRates = rates(ratesBroker, charged, now, exitSide, exchange);
			if (exitRates.isEmpty()) {
				throw noRates(ratesBroker, charged);
			}
			boolean exitDp = delivery && !sameDay && exitSide == OrderSide.SELL;
			breakeven = solve(entry.total(), exitRates, quantity, units, q.entryPrice(), q.side(), exitDp);
			BigDecimal exitPrice = q.exitPrice() != null ? q.exitPrice() : breakeven;
			exit = ChargesCalculator.calculate(exitRates, quantity, exitPrice, exitDp, units);
			breakevenPoints = breakeven.subtract(q.entryPrice()).abs();
			if (q.exitPrice() != null) {
				BigDecimal move = q.side() == OrderSide.BUY ? q.exitPrice().subtract(q.entryPrice())
						: q.entryPrice().subtract(q.exitPrice());
				gross = money(move.multiply(BigDecimal.valueOf(quantity)).multiply(units));
			} else {
				notes.add("No exit price: the exit is charged at the breakeven price.");
			}
			if (delivery && sameDay) {
				notes.add("Bought and sold the same day: both legs are charged as intraday, with no DP.");
			} else if (entryDp || exitDp) {
				notes.add("DP is charged on the sell, once per scrip a day.");
			}
			if (segment == Segment.OPT) {
				notes.add("Held to expiry instead, a bought option in the money pays STT on its intrinsic value: ask"
						+ " with settle.");
			}
		}
		BigDecimal total = entry.total().add(exit.total());
		BigDecimal net = gross == null ? null : gross.subtract(total);
		if (units.compareTo(BigDecimal.ONE) != 0) {
			notes.add("One quantity is " + units.stripTrailingZeros().toPlainString() + " units: every value counts them.");
		}
		if (contract.freezeQuantity() != null && quantity > contract.freezeQuantity()) {
			notes.add("Above the freeze limit of " + contract.freezeQuantity() + " for " + contract.freezeOf()
					+ ": a plan this size is refused.");
		}
		if (product == Product.MTF) {
			notes.add("MTF interest is not included.");
		}
		if (brokers.simulated(broker)) {
			notes.add(BrokerProfile.name(broker) + " is charged with " + ratesBroker + " rates, as the same trade would be live.");
		}
		return new Estimate(broker, ratesBroker, instrument, segment, product, q.side(), quantity, units,
				q.entryPrice(), q.exitPrice(), sameDay, atExpiry, q.settlePrice(), intrinsic, entry, exit, total, breakeven,
				breakevenPoints, gross, net, List.copyOf(notes));
	}

	/**
	 * The exit price p where the move pays both legs: |p - entry| x quantity x units = entry charges + exit
	 * charges at p. The exit's charges change little with p, so a few steps settle it; rounded away from
	 * the entry, to the paisa, so the price shown does cover the charges.
	 */
	private static BigDecimal solve(BigDecimal entryCharges, Map<Component, ChargeRate> exitRates, int quantity,
			BigDecimal units, BigDecimal entryPrice, OrderSide side, boolean exitDp) {
		BigDecimal per = BigDecimal.valueOf(quantity).multiply(units);
		BigDecimal p = entryPrice;
		for (int i = 0; i < SOLVE_STEPS; i++) {
			BigDecimal exitCharges = exitRates.isEmpty() || p.signum() <= 0 ? BigDecimal.ZERO
					: ChargesCalculator.calculate(exitRates, quantity, p, exitDp, units).total();
			BigDecimal points = entryCharges.add(exitCharges).divide(per, 6, RoundingMode.HALF_UP);
			BigDecimal next = side == OrderSide.BUY ? entryPrice.add(points) : entryPrice.subtract(points);
			if (next.compareTo(p) == 0) {
				break;
			}
			p = next;
		}
		return p.max(BigDecimal.ZERO).setScale(2, side == OrderSide.BUY ? RoundingMode.CEILING : RoundingMode.FLOOR);
	}

	/** An option's strike and kind, from the rates broker's instrument list. */
	private record Option(BigDecimal strike, boolean call) {

		BigDecimal intrinsic(BigDecimal settle) {
			BigDecimal in = call ? settle.subtract(strike) : strike.subtract(settle);
			return in.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
		}

		/** The settlement price at which the option is worth {@code intrinsic}, on the side that pays it. */
		BigDecimal settleFor(BigDecimal intrinsic, boolean longSide) {
			BigDecimal settle = call ? strike.add(intrinsic) : strike.subtract(intrinsic);
			return settle.max(BigDecimal.ZERO).setScale(2,
					call == longSide ? RoundingMode.CEILING : RoundingMode.FLOOR);
		}
	}

	private Option option(String ratesBroker, String instrument) {
		int colon = instrument.indexOf(':');
		InstrumentView view = instruments.find(ratesBroker, instrument.substring(0, colon), instrument.substring(colon + 1))
				.orElseThrow(() -> new TradingException(TradingError.INSTRUMENT_UNKNOWN, instrument + " is not on " + ratesBroker
						+ "'s instrument list here, so its strike is unknown. Load the list and try again."));
		String type = view.instrumentType() == null ? "" : view.instrumentType().toUpperCase(Locale.ROOT);
		if (view.strike() == null || !(type.equals("CE") || type.equals("PE"))) {
			throw new TradingException(TradingError.INVALID_REQUEST, instrument + " is not an option on the list.");
		}
		return new Option(view.strike(), type.equals("CE"));
	}

	private static TradingException noRates(String broker, Segment segment) {
		return new TradingException(TradingError.NO_CHARGE_RATES,
				"No " + broker + " rates for " + segment + ": an admin adds them in charge rates.");
	}

	private static BigDecimal money(BigDecimal value) {
		return value.setScale(2, RoundingMode.HALF_UP);
	}

	private Map<Component, ChargeRate> rates(String broker, Segment segment, Instant at, OrderSide side,
			String exchange) {
		return rates.inForce(broker, segment, at, side, exchange);
	}
}
