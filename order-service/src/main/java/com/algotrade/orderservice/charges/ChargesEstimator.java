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
 *       paper uses the rates of the broker the trader is logged in to;</li>
 *   <li>every value counts the contract multiplier (MCX, CDS, BCD: price x quantity x multiplier);</li>
 *   <li>delivery (CNC, MTF) bought and sold the same day is charged as intraday on both legs, with no
 *       DP; held overnight, the leg that sells pays DP;</li>
 *   <li>an NFO or BFO option held to expiry ({@code settle}: the underlying's settlement price) has no exit
 *       trade: bought and in the money, it is exercised and pays the {@link Segment#OPT_EXERCISE} charges
 *       (STT on the intrinsic value); sold, it pays nothing more; out of the money it expires worthless;</li>
 *   <li>breakeven is the exit price (at expiry: the settlement price) where the move pays every charge of
 *       both legs; the exit's charges depend on it, so it is solved, not guessed.</li>
 * </ul>
 * MTF shares held overnight also cost interest on the amount borrowed and pledge charges ({@link MtfRates}): the
 * interest is counted when the days held and the trader's own money are given. Not included: an order split into
 * several fills (brokerage is per order, so each extra fill can add a flat fee).
 */
@Service
public class ChargesEstimator {

	/**
	 * The legs and what they make together. P&amp;L is null when neither an exit nor a settlement price was
	 * given. At expiry {@code exit} is the exercise (or nothing), {@code intrinsic} the value per unit it
	 * settles at, and {@code breakeven} a settlement price. {@code holding} is what holding MTF shares costs (null:
	 * nothing, or no rate is kept).
	 */
	public record Estimate(String broker, String ratesBroker, String instrument, Segment segment, Product product,
			OrderSide side, int quantity, BigDecimal multiplier, BigDecimal entryPrice, BigDecimal exitPrice,
			boolean sameDay, boolean atExpiry, BigDecimal settlePrice, BigDecimal intrinsic, Breakdown entry,
			Breakdown exit, Holding holding, BigDecimal total, BigDecimal breakeven, BigDecimal breakevenPoints, BigDecimal grossPnl,
			BigDecimal netPnl, List<String> notes) {}

	/**
	 * The cost of holding MTF shares, GST included.
	 *
	 * @param days     nights held (0: not said, so no interest is counted)
	 * @param borrowed what the broker funds: the value less the trader's own money (null: not said)
	 * @param pledge   pledging them and unpledging them on the sale
	 */
	public record Holding(int days, BigDecimal borrowed, BigDecimal interest, BigDecimal pledge, BigDecimal total) {}

	/**
	 * The questions: {@code side} is the entry's; a null product is CNC on NSE or BSE, NRML elsewhere;
	 * {@code settlePrice} (options on NFO or BFO only): held to expiry, settled at this underlying price;
	 * {@code days} and {@code ownMoney} (MTF only): the nights held and the margin paid, for the interest.
	 */
	public record Request(String broker, String instrument, Product product, OrderSide side, int quantity,
			BigDecimal entryPrice, BigDecimal exitPrice, boolean sameDay, BigDecimal settlePrice, Integer days,
			BigDecimal ownMoney) {

		public Request(String broker, String instrument, Product product, OrderSide side, int quantity,
				BigDecimal entryPrice, BigDecimal exitPrice, boolean sameDay) {
			this(broker, instrument, product, side, quantity, entryPrice, exitPrice, sameDay, null, null, null);
		}
	}

	private static final int SOLVE_STEPS = 8;
	static final int MAX_DAYS = 3650;

	private final ChargeRateBook rates;
	private final MtfRates mtf;
	private final BrokerRegistry brokers;
	private final ContractSpecs contracts;
	private final InstrumentService instruments;
	private final Clock clock;

	public ChargesEstimator(ChargeRateBook rates, MtfRates mtf, BrokerRegistry brokers, ContractSpecs contracts,
			InstrumentService instruments, Clock clock) {
		this.rates = rates;
		this.mtf = mtf;
		this.brokers = brokers;
		this.contracts = contracts;
		this.instruments = instruments;
		this.clock = clock;
	}

	/** @param userId who asks: paper is charged as the broker they are logged in to */
	public Estimate estimate(long userId, Request q) {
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
		if (q.days() != null && (q.days() < 0 || q.days() > MAX_DAYS) || q.ownMoney() != null && q.ownMoney().signum() < 0) {
			throw new TradingException(TradingError.INVALID_REQUEST, "days is 0 to " + MAX_DAYS + ", and own money 0 or more.");
		}
		String broker = q.broker().trim().toUpperCase(Locale.ROOT);
		String instrument = q.instrument() == null ? "" : q.instrument().trim().toUpperCase(Locale.ROOT);
		String exchange = Segment.exchangeOf(instrument);
		boolean equity = Exchange.find(exchange).map(Exchange::isEquity).orElse(false);
		Product product = q.product() != null ? q.product() : Product.overnight(equity);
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
		String ratesBroker = brokers.marketCode(broker, userId);
		if (ratesBroker == null) {
			throw new TradingException(TradingError.NO_CHARGE_RATES,
					"Paper has no price feed broker (app.paper.price-feed), so no rates price its trades.");
		}
		Contract contract = contracts.contract(userId, broker, instrument);
		if (contract.problem() != null) {
			throw new TradingException(TradingError.NO_MULTIPLIER, contract.problem());
		}
		BigDecimal units = contract.units();

		boolean delivery = segment.isDelivery();
		boolean sameDay = delivery ? q.sameDay() : segment == Segment.EQ_INTRADAY;
		Leg legs = new Leg(ratesBroker, segment, exchange, clock.instant(), delivery && sameDay);
		OrderSide exitSide = q.side() == OrderSide.BUY ? OrderSide.SELL : OrderSide.BUY;
		Map<Component, ChargeRate> entryRates = rates(legs, q.side());
		boolean entryDp = delivery && !sameDay && q.side() == OrderSide.SELL;
		int quantity = q.quantity();
		Breakdown entry = ChargesCalculator.calculate(entryRates, quantity, q.entryPrice(), entryDp, units);
		List<String> notes = new ArrayList<>();
		Holding holding = segment == Segment.EQ_MTF && !sameDay ? holding(q, legs, entry.turnover(), notes) : null;
		BigDecimal before = holding == null ? entry.total() : entry.total().add(holding.total());

		Breakdown exit;
		BigDecimal breakeven;
		BigDecimal breakevenPoints;
		BigDecimal gross = null;
		BigDecimal intrinsic = null;
		if (atExpiry) {
			Option option = option(brokers.listCode(broker), instrument);
			boolean longSide = q.side() == OrderSide.BUY;
			Map<Component, ChargeRate> exerciseRates = longSide
					? rates(new Leg(ratesBroker, Segment.OPT_EXERCISE, exchange, legs.at(), false), OrderSide.BUY) : Map.of();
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
			Map<Component, ChargeRate> exitRates = rates(legs, exitSide);
			boolean exitDp = delivery && !sameDay && exitSide == OrderSide.SELL;
			breakeven = solve(before, exitRates, quantity, units, q.entryPrice(), q.side(), exitDp);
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
		BigDecimal total = before.add(exit.total());
		BigDecimal net = gross == null ? null : gross.subtract(total);
		if (units.compareTo(BigDecimal.ONE) != 0) {
			notes.add("One quantity is " + units.stripTrailingZeros().toPlainString() + " units: every value counts them.");
		}
		if (contract.freezeQuantity() != null && quantity > contract.freezeQuantity()) {
			notes.add("Above the freeze limit of " + contract.freezeQuantity() + " for " + contract.freezeOf()
					+ ": a plan this size is refused.");
		}
		if (brokers.simulated(broker)) {
			notes.add(BrokerProfile.name(broker) + " is charged with " + BrokerProfile.name(ratesBroker) + "'s rates, as the same trade would be live.");
		}
		return new Estimate(broker, ratesBroker, instrument, segment, product, q.side(), quantity, units,
				q.entryPrice(), q.exitPrice(), sameDay, atExpiry, q.settlePrice(), intrinsic, entry, exit, holding, total, breakeven,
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

	private Option option(String listCode, String instrument) {
		int colon = instrument.indexOf(':');
		InstrumentView view = instruments.find(listCode, instrument.substring(0, colon), instrument.substring(colon + 1))
				.orElseThrow(() -> new TradingException(TradingError.INSTRUMENT_UNKNOWN, instrument + " is not on " + listCode
						+ "'s instrument list here, so its strike is unknown. Load the list and try again."));
		String type = view.instrumentType() == null ? "" : view.instrumentType().toUpperCase(Locale.ROOT);
		if (view.strike() == null || !(type.equals("CE") || type.equals("PE"))) {
			throw new TradingException(TradingError.INVALID_REQUEST, instrument + " is not an option on the list.");
		}
		return new Option(view.strike(), type.equals("CE"));
	}

	private static TradingException noRates(String broker, Segment segment) {
		return new TradingException(TradingError.NO_CHARGE_RATES,
				"No " + BrokerProfile.name(broker) + " rates for " + segment + ": an admin adds them in charge rates.");
	}

	private static BigDecimal money(BigDecimal value) {
		return value.setScale(2, RoundingMode.HALF_UP);
	}

	/** What the shares cost while they are held with the broker's money; null when the broker's rates are not kept. */
	private Holding holding(Request q, Leg leg, BigDecimal value, List<String> notes) {
		BigDecimal pledge = mtf.pledge(leg.broker(), leg.exchange(), leg.at()).map(MtfRates.Cost::total).orElse(null);
		BigDecimal borrowed = q.ownMoney() == null ? null : value.subtract(q.ownMoney()).max(BigDecimal.ZERO);
		int days = q.days() == null ? 0 : q.days();
		BigDecimal daily = mtf.interest(leg.broker(), leg.exchange(), borrowed == null ? BigDecimal.ZERO : borrowed, leg.at())
				.map(MtfRates.Cost::total).orElse(null);
		if (pledge == null || daily == null) {
			notes.add("No " + leg.broker() + " rates for MTF interest and pledging: they are not included.");
			return null;
		}
		notes.add(days > 0 && borrowed != null
				? "MTF interest for " + days + (days == 1 ? " day" : " days") + " on the amount borrowed is included."
				: "MTF interest is not included: it is charged for every day the shares are held.");
		BigDecimal interest = daily.multiply(BigDecimal.valueOf(days));
		BigDecimal pledges = pledge.multiply(BigDecimal.TWO);
		return new Holding(days, borrowed, interest, pledges, interest.add(pledges));
	}

	/** What a leg is charged by: the broker's rates of its segment; {@code sameDay}: shares not delivered. */
	private record Leg(String broker, Segment segment, String exchange, Instant at, boolean sameDay) {}

	/** The rates of a leg on {@code side}, or 409 NO_CHARGE_RATES. */
	private Map<Component, ChargeRate> rates(Leg leg, OrderSide side) {
		Map<Component, ChargeRate> found = leg.sameDay()
				? rates.sameDay(leg.broker(), leg.segment(), leg.at(), side, leg.exchange())
				: rates.inForce(leg.broker(), leg.segment(), leg.at(), side, leg.exchange());
		if (found.isEmpty()) {
			throw noRates(leg.broker(), leg.sameDay() ? Segment.EQ_INTRADAY : leg.segment());
		}
		return found;
	}
}
