package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.model.BasketMargin;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.config.StrategyProperties;
import com.algotrade.orderservice.contracts.ContractSpecs;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Listing;
import com.algotrade.orderservice.discipline.Margin;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.discipline.StrategyLeg;
import com.algotrade.orderservice.discipline.StrategyRequest;
import com.algotrade.orderservice.discipline.TradingRules;
import com.algotrade.orderservice.instruments.InstrumentService;
import com.algotrade.orderservice.trading.StrategyDtos.LegBody;
import com.algotrade.orderservice.trading.StrategyDtos.StrategyBody;

/**
 * What a strategy is judged on, read before any lock or transaction is taken: each leg's contract, price and entry
 * limit, the margin of all of them together, and a live broker's free funds.
 */
@Component
class StrategyInputs {

	/**
	 * @param request what the engine judges
	 * @param draft   what is placed when it approves
	 * @param margin  for all legs together
	 * @param on      the first leg, for what they share: the underlying's sector
	 * @param funds   free at a live broker; null for paper, whose money AlgoTrade keeps
	 */
	record Read(StrategyRequest request, StrategyDraft draft, Margin margin, PlanInstrument on, BigDecimal funds) {}

	/** What the broker blocks for all legs together, and for each alone (its share follows that). */
	private record Margins(Margin together, List<BigDecimal> each) {}

	private final BrokerSides sides;
	private final PlanInputs inputs;
	private final PlanService plans;
	private final InstrumentService instruments;
	private final ContractSpecs contracts;
	private final ExpiryHours expiries;
	private final StrategyProperties settings;

	StrategyInputs(BrokerSides sides, PlanInputs inputs, PlanService plans, InstrumentService instruments,
			ContractSpecs contracts, ExpiryHours expiries, StrategyProperties settings) {
		this.sides = sides;
		this.inputs = inputs;
		this.plans = plans;
		this.instruments = instruments;
		this.contracts = contracts;
		this.expiries = expiries;
		this.settings = settings;
	}

	Read read(long userId, StrategyBody body, String brokerCode, TradingRules rules, Instant now) {
		Broker broker = sides.broker(brokerCode);
		boolean live = !broker.profile().simulated();
		List<PlanInstrument> on = instruments(brokerCode, body.legs(), now);
		List<String> names = on.stream().map(PlanInstrument::name).toList();
		Map<String, DayQuote> quotes = quotes(userId, broker, names);

		List<StrategyLeg> legs = new ArrayList<>();
		List<PlanRequest> entries = new ArrayList<>();
		List<PlanFacts> facts = new ArrayList<>();
		Product product = body.product() == null ? Product.NRML : body.product();
		for (int i = 0; i < names.size(); i++) {
			LegBody asked = body.legs().get(i);
			PlanInstrument option = on.get(i);
			Listing listing = live ? instruments.listing(userId, brokerCode, option.name()) : null;
			BigDecimal tick = listing instanceof Listing.Listed listed ? listed.tickSize() : null;
			DayQuote quote = quotes.get(option.name());
			BigDecimal last = quote == null ? null : quote.lastPrice();
			BigDecimal limit = last == null ? null
					: ProtectedPrice.beyond(last, OrderSide.entering(asked.side()), settings.entryLimitPercent(), tick);
			InstrumentSnapshot contract = option.snapshot();
			legs.add(new StrategyLeg(option.name(), asked.side(), InstrumentSnapshot.CALL.equals(contract.instrumentType()),
					contract.strike(), contract.expiry(), asked.quantity(), contract.lotSize(), limit,
					quote == null ? null : new Quote(option.name(), last, quote.at()), listing,
					contracts.contract(userId, brokerCode, option.name())));
			entries.add(plans.resolve(new PlanRequest(brokerCode, option.name(), asked.side(), EntryType.LIMIT, limit, null,
					null, asked.quantity(), new EntryChoices(product, null, null, null, null))));
			facts.add(new PlanFacts(last, tick, contract, option.sector(), rules.stopPlacementSeconds()));
		}
		String underlying = on.getFirst().snapshot().underlying();
		StrategyRequest request = new StrategyRequest(underlying, legs, product, body.stopLoss(), body.target());
		Margins margins = margins(userId, broker, legs, entries);
		List<StrategyDraft.Leg> drafts = new ArrayList<>();
		for (int i = 0; i < legs.size(); i++) {
			drafts.add(new StrategyDraft.Leg(entries.get(i), facts.get(i), legs.get(i).contract().units(), margins.each().get(i)));
		}
		return new Read(request, new StrategyDraft(brokerCode, body.name().trim(), underlying, product, body.stopLoss(),
				body.target(), drafts), margins.together(), on.getFirst(), live ? funds(userId, broker, names.getFirst()) : null);
	}

	/** Each leg on its broker's list: options of one underlying on one exchange, each named once, none expired. */
	private List<PlanInstrument> instruments(String brokerCode, List<LegBody> legs, Instant now) {
		Set<String> seen = new HashSet<>();
		List<PlanInstrument> found = new ArrayList<>();
		for (LegBody leg : legs) {
			PlanInstrument option = inputs.instrument(brokerCode, Instruments.normalize(leg.instrument()), now);
			if (option.snapshot() == null || !option.snapshot().isOption()) {
				throw new TradingException(TradingError.INVALID_CHOICES, option.name() + " is not an option: a strategy is made"
						+ " of options only.");
			}
			if (!seen.add(option.name())) {
				throw new TradingException(TradingError.INVALID_CHOICES, option.name() + " is there twice: put it in one leg.");
			}
			expiries.requireTrading(option, now);
			found.add(option);
		}
		if (found.stream().map(StrategyInputs::market).distinct().count() > 1) {
			throw new TradingException(TradingError.INVALID_CHOICES, "The legs of a strategy are options on one underlying.");
		}
		return found;
	}

	private static String market(PlanInstrument option) {
		return option.name().substring(0, option.name().indexOf(':')) + "|" + option.snapshot().underlying();
	}

	private static Map<String, DayQuote> quotes(long userId, Broker broker, List<String> names) {
		try {
			return broker.prices().dayQuotes(userId, names);
		} catch (BrokerDataException e) {
			throw PlanInputs.refusal(e);
		}
	}

	private static BigDecimal funds(long userId, Broker broker, String instrument) {
		try {
			return broker.account().availableFunds(userId, instrument);
		} catch (BrokerDataException e) {
			throw PlanInputs.refusal(e);
		}
	}

	/**
	 * What the broker blocks for the legs placed together, counting what they hedge (paper: its feed broker's). When it
	 * cannot be read: a live broker refuses, as for its funds; on paper the premium is counted where every leg is
	 * bought, and with one sold nothing can be decided on funds.
	 */
	private static Margins margins(long userId, Broker broker, List<StrategyLeg> legs, List<PlanRequest> entries) {
		List<BigDecimal> values = legs.stream().map(StrategyInputs::value).toList();
		if (legs.stream().anyMatch(leg -> leg.price() == null)) {
			return new Margins(Margin.unknown("A leg has no price."), values);
		}
		List<MarginOrder> orders = entries.stream().map(entry -> MarginOrders.entry(entry, entry.quantity())).toList();
		String whose = PlanInputs.marginBroker(broker, userId);
		String why;
		try {
			BasketMargin margin = broker.account().basketMargin(userId, orders).orElse(null);
			if (margin != null) {
				return new Margins(Margin.of(margin.combined(), whose + "'s margin for all legs together"), margin.each());
			}
			why = whose + " gives no margin for several orders together";
		} catch (BrokerDataException e) {
			if (!broker.profile().simulated()) {
				throw PlanInputs.refusal(e);
			}
			why = whose + "'s margin could not be read (" + e.getMessage() + ")";
		}
		boolean sold = legs.stream().anyMatch(leg -> leg.side() == Side.SHORT);
		return new Margins(sold ? Margin.unknown("Selling an option needs the broker's margin for it, and " + why + ".")
				: Margin.fullValue(why + "."), values);
	}

	private static BigDecimal value(StrategyLeg leg) {
		return leg.price() == null ? BigDecimal.ZERO : leg.price().multiply(BigDecimal.valueOf(leg.quantity()))
				.multiply(leg.contract().units()).setScale(2, RoundingMode.HALF_UP);
	}
}
