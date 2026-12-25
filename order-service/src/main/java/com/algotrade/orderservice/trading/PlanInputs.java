package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.charges.Segment;
import com.algotrade.orderservice.discipline.AccountState;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Listing;
import com.algotrade.orderservice.discipline.Margin;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.discipline.TradingRules;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.instruments.InstrumentService;
import com.algotrade.orderservice.killswitch.KillSwitchService;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.settings.SettingsService;

/**
 * What a plan is judged on: the rules binding the trader, a live broker's data (its price, the funds
 * free there and what its instrument list says), and the account's state with its kill switch.
 * Broker data is read before any lock or transaction is taken.
 */
@Component
class PlanInputs {

	/** A live broker's price and free funds, and what its instrument list says about the instrument. */
	record Live(Quote quote, BigDecimal funds, Listing listing) {}

	/** Options sold: their margin is many times their value, so the value never stands in for it. */
	private static final Set<Segment> OPTIONS = EnumSet.of(Segment.OPT, Segment.CUR_OPT, Segment.COM_OPT);

	private final SettingsService settings;
	private final BrokerSides sides;
	private final InstrumentService instruments;
	private final AccountStateService states;
	private final KillSwitchService killSwitches;

	PlanInputs(SettingsService settings, BrokerSides sides, InstrumentService instruments, AccountStateService states,
			KillSwitchService killSwitches) {
		this.settings = settings;
		this.sides = sides;
		this.instruments = instruments;
		this.states = states;
		this.killSwitches = killSwitches;
	}

	/**
	 * The rules binding the user at {@code brokerCode}, on that broker's side: on paper their own paper
	 * values, else their roles'; on live the admin's locks, else their own live values, else their
	 * roles'. Until an admin has set every rule for the user's role, nothing can be checked or placed
	 * (409 RULES_NOT_SET).
	 */
	TradingRules rules(long userId, Set<String> roles, String brokerCode) {
		Map<String, String> values = settings.resolvedForTrader(userId, roles, TradingMode.of(brokerCode), brokerCode);
		List<String> missing = TradingRules.KEYS.stream().filter(key -> values.get(key) == null).toList();
		if (!missing.isEmpty()) {
			throw new TradingException(TradingError.RULES_NOT_SET, "Your trading rules are not set yet ("
					+ String.join(", ", settings.labels(missing))
					+ "). An admin sets them for your role in Trading defaults.");
		}
		return TradingRules.from(values::get);
	}

	/**
	 * Null for a simulated broker, whose money AlgoTrade keeps (read under the lock). For a live one:
	 * its data now, or a refusal that says why.
	 *
	 * @param instrument null: no price needed (the status screen)
	 */
	Live live(long userId, String brokerCode, String instrument) {
		Broker broker = sides.broker(brokerCode);
		if (broker.profile().simulated()) {
			return null;
		}
		try {
			Quote quote = instrument == null ? null : broker.prices().quote(userId, instrument).orElse(null);
			BigDecimal funds = broker.account().availableFunds(userId, instrument);
			return new Live(quote, funds, instruments.listing(userId, brokerCode, instrument));
		} catch (BrokerDataException e) {
			throw refusal(e);
		}
	}

	/**
	 * What the broker blocks for the plan's entry, per unit: its margin for the order now, counting the open
	 * positions (paper: its feed broker's, with the trader's login), read before any lock or transaction. The
	 * quantity priced is the plan's, or one lot when the engine sizes it. A live broker that cannot be read
	 * refuses the plan as for its funds; a simulated one, or a broker that cannot price an order, counts the
	 * full value and says so, except for an option sold, whose margin the value would understate: nothing is
	 * decided on funds then.
	 *
	 * @param quote the price a market entry is judged at (null: none, and the plan fails PRICE anyway)
	 */
	Margin margin(long userId, PlanRequest plan, Live data, Quote quote) {
		BigDecimal price = plan.entryType() == EntryType.LIMIT ? plan.entryPrice() : quote == null ? null : quote.lastPrice();
		if (price == null || price.signum() <= 0) {
			return Margin.FULL_VALUE;
		}
		Broker broker = sides.broker(plan.brokerCode());
		int quantity = plan.quantity() != null && plan.quantity() > 0 ? plan.quantity() : lot(plan, data, broker);
		boolean limit = plan.entryType() == EntryType.LIMIT;
		MarginOrder order = new MarginOrder(plan.instrument(), plan.side() == Side.LONG ? OrderSide.BUY : OrderSide.SELL,
				limit ? OrderType.LIMIT : OrderType.MARKET, plan.choices().product(), quantity, limit ? price : null, null);
		String whose = BrokerProfile.name(marginBroker(broker));
		try {
			Optional<BigDecimal> total = broker.account().requiredMargin(userId, order);
			if (total.isPresent()) {
				return Margin.of(total.get().divide(BigDecimal.valueOf(quantity), 6, RoundingMode.HALF_UP), whose + "'s margin");
			}
			return without(plan, whose + " gives no margin for an order");
		} catch (BrokerDataException e) {
			if (!broker.profile().simulated()) {
				throw refusal(e);
			}
			return without(plan, whose + "'s margin could not be read (" + e.getMessage() + ")");
		}
	}

	private static Margin without(PlanRequest plan, String why) {
		boolean optionSold = plan.side() == Side.SHORT
				&& OPTIONS.contains(Segment.of(plan.instrument(), plan.choices().product()));
		return optionSold ? Margin.unknown("Selling an option needs the broker's margin for it, and " + why + ".")
				: Margin.fullValue(why + ".");
	}

	/**
	 * A future's or option's snapshot from its broker's list (paper: its feed's), taken as the plan is made
	 * and kept on it, so its expiry is settled from what the list said then; null for shares. A contract
	 * the list here does not have, or gives without its terms, takes no plan (409 INSTRUMENT_UNKNOWN):
	 * it could not be settled when it expires.
	 */
	InstrumentSnapshot snapshot(String brokerCode, String instrument, Instant now) {
		int colon = instrument == null ? -1 : instrument.indexOf(':');
		boolean derivative = Exchange.ofInstrument(instrument).map(e -> !e.isEquity()).orElse(false);
		if (!derivative || colon <= 0) {
			return null;
		}
		String listedAt = marginBroker(sides.broker(brokerCode));
		return instruments.find(listedAt, instrument.substring(0, colon), instrument.substring(colon + 1))
				.flatMap(view -> InstrumentSnapshot.of(view, listedAt, now))
				.orElseThrow(() -> new TradingException(TradingError.INSTRUMENT_UNKNOWN, instrument + " is not on "
						+ BrokerProfile.name(listedAt) + "'s instrument list here (or it is there without its expiry and"
						+ " strike), so its contract details cannot be kept with the plan and it could not be settled"
						+ " at expiry. Load the list and try again."));
	}

	/** The broker whose margin a plan is priced with: its own, or a simulated broker's price feed. */
	private static String marginBroker(Broker broker) {
		String feed = broker.profile().marketCode();
		return feed != null ? feed : broker.code();
	}

	/** One lot: from today's list (paper: its feed's list), else 1. */
	private int lot(PlanRequest plan, Live data, Broker broker) {
		if (data != null) {
			return data.listing() instanceof Listing.Listed listed ? listed.lotSize() : 1;
		}
		int colon = plan.instrument() == null ? -1 : plan.instrument().indexOf(':');
		if (colon <= 0) {
			return 1;
		}
		return instruments.find(marginBroker(broker), plan.instrument().substring(0, colon),
				plan.instrument().substring(colon + 1)).map(view -> Math.max(1, view.lotSize())).orElse(1);
	}

	/** For a simulated broker ({@code data} null): its price now, read before any transaction. */
	Quote paperQuote(long userId, String brokerCode, Live data, String instrument) {
		return data == null ? sides.broker(brokerCode).prices().quote(userId, instrument).orElse(null) : null;
	}

	/**
	 * The account's state at {@code brokerCode} with {@code cash} free, its daily loss counted per
	 * broker when the rules say so, and the kill switch that covers it.
	 *
	 * @param instrument null: no instrument (the status screen)
	 */
	AccountState state(long userId, BigDecimal cash, String brokerCode, TradingRules rules, String instrument) {
		return states.stateOf(userId, cash, brokerCode, rules.dailyLossPerBroker() ? brokerCode : null, instrument)
				.withKillSwitch(killSwitches.activeReason(userId, brokerCode));
	}

	/** A broker that cannot answer: 409 BROKER_LOGIN_REQUIRED without a login, else 503 BROKER_DATA_UNAVAILABLE. */
	static TradingException refusal(BrokerDataException e) {
		return e.reason() == BrokerDataException.Reason.NOT_LOGGED_IN
				? new TradingException(TradingError.BROKER_LOGIN_REQUIRED, e.getMessage())
				: new TradingException(TradingError.BROKER_DATA_UNAVAILABLE, e.getMessage());
	}
}
