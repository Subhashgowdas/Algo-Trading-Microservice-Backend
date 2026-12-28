package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.model.BasketMargin;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.contracts.ContractSpecs;
import com.algotrade.orderservice.discipline.AccountState;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.DisciplineEngine;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Intraday;
import com.algotrade.orderservice.discipline.Listing;
import com.algotrade.orderservice.discipline.Margin;
import com.algotrade.orderservice.discipline.MarketSession;
import com.algotrade.orderservice.discipline.PlanChange;
import com.algotrade.orderservice.discipline.PlanPrices;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.discipline.TradingRules;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.killswitch.KillSwitchService;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.trading.PlanInputs.Live;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;

/**
 * A plan's life from the API: checked by the discipline engine, submitted, changed, converted, exited
 * or cancelled. Orders themselves belong to the {@link OrderManager}; these methods carry no
 * transaction at all, because an order must be committed before the broker is called (reads go
 * through {@link PlanViews#reading}).
 * <p>
 * A plan for a live broker is judged on that broker's data: its last price and the funds free there
 * ({@link PlanInputs#live}). They are read before the user's lock is taken, so no broker call runs
 * inside a database transaction; without them nothing is decided (no login: 409, broker not
 * answering: 503).
 */
@Service
public class PlanService {

	private final BrokerSides sides;
	private final PlanInputs inputs;
	private final PlanViews views;
	private final ConversionCheck conversions;
	private final PaperAccounts accounts;
	private final OrderManager manager;
	private final ContractSpecs contracts;
	private final IntradayHours intraday;
	private final MarketHours market;
	private final ExpiryHours expiries;
	private final KillSwitchService killSwitches;
	private final Clock clock;
	private final TransactionTemplate write;

	PlanService(BrokerSides sides, PlanInputs inputs, PlanViews views, ConversionCheck conversions,
			PaperAccounts accounts, OrderManager manager, ContractSpecs contracts, IntradayHours intraday,
			MarketHours market, ExpiryHours expiries, KillSwitchService killSwitches, Clock clock,
			PlatformTransactionManager transactionManager) {
		this.sides = sides;
		this.inputs = inputs;
		this.views = views;
		this.conversions = conversions;
		this.accounts = accounts;
		this.manager = manager;
		this.contracts = contracts;
		this.intraday = intraday;
		this.market = market;
		this.expiries = expiries;
		this.killSwitches = killSwitches;
		this.clock = clock;
		this.write = new TransactionTemplate(transactionManager);
	}

	/** What the engine would decide, without placing anything (the ticket's live preview). */
	public Decision check(long userId, Set<String> roles, PlanRequest asked) {
		BrokerSides.requireSide(asked.brokerCode());
		PlanRequest request = resolve(asked);
		PlanInstrument on = inputs.instrument(request.brokerCode(), request.instrument(), clock.instant());
		expiries.requireTrading(on, clock.instant());
		TradingRules rules = inputs.rules(userId, roles, request.brokerCode());
		Live data = inputs.live(userId, request.brokerCode(), request.instrument());
		Quote paperQuote = inputs.paperQuote(userId, request.brokerCode(), data, request.instrument());
		Contract contract = contracts.contract(userId, request.brokerCode(), request.instrument()).struckAt(on.strike());
		Margin margin = inputs.margin(userId, request, data, data == null ? paperQuote : data.quote());
		return write.execute(status -> decide(userId, data == null ? accounts.locked(userId) : null, request, rules,
				data, paperQuote, contract, margin, on));
	}

	/**
	 * Decides the plan; an approved plan sets its money aside and sends its entry. The same
	 * {@code clientKey} again returns the first plan, placing nothing.
	 * <p>
	 * With a kill switch on, a new plan is refused here (409 KILL_SWITCH), before it asks a broker for a
	 * price or waits for the user's lock: a runaway strategy must not hold up the cancelling of its own
	 * entries. The engine checks the switch again under the lock, for a plan already past this point.
	 */
	public PlanView submit(long userId, Set<String> roles, PlanRequest asked, String clientKey) {
		BrokerSides.requireSide(asked.brokerCode());
		String stopped = killSwitches.activeReason(userId, asked.brokerCode());
		if (stopped != null) {
			return views.placed(userId, clientKey).orElseThrow(() -> new TradingException(TradingError.KILL_SWITCH,
					"Kill switch is on: " + stopped));
		}
		PlanRequest request = resolve(asked);
		PlanInstrument on = inputs.instrument(request.brokerCode(), request.instrument(), clock.instant());
		expiries.requireTrading(on, clock.instant());
		TradingRules rules = inputs.rules(userId, roles, request.brokerCode());
		Live data = inputs.live(userId, request.brokerCode(), request.instrument());
		BigDecimal judged = data == null || data.quote() == null ? null : data.quote().lastPrice();
		BigDecimal tick = data != null && data.listing() instanceof Listing.Listed listed ? listed.tickSize() : null;
		Quote paperQuote = inputs.paperQuote(userId, request.brokerCode(), data, request.instrument());
		Contract contract = contracts.contract(userId, request.brokerCode(), request.instrument()).struckAt(on.strike());
		Margin margin = inputs.margin(userId, request, data, data == null ? paperQuote : data.quote());
		PlanFacts facts = new PlanFacts(judged, tick, on.snapshot(), on.sector(), rules.stopPlacementSeconds());
		long planId = manager.submit(userId, request, clientKey, facts,
				account -> decide(userId, account, request, rules, data, paperQuote, contract, margin, on));
		return views.fresh(userId, planId);
	}

	/** What new positions may still use at the broker: deployable capital less the margin in use. */
	public BigDecimal availableMargin(long userId, Set<String> roles, String brokerCode) {
		BrokerSides.requireSide(brokerCode);
		TradingRules rules = inputs.rules(userId, roles, brokerCode);
		Live data = inputs.live(userId, brokerCode, null);
		return write.execute(status -> availableMargin(userId, brokerCode, rules,
				data == null ? accounts.locked(userId).getCash() : data.funds()));
	}

	private BigDecimal availableMargin(long userId, String brokerCode, TradingRules rules, BigDecimal cash) {
		return DisciplineEngine.status(rules, inputs.state(userId, cash, brokerCode, rules, PlanInstrument.NONE), clock.instant())
				.availableMargin();
	}

	/**
	 * The margin a live broker blocks for {@code orders} together, or null when it cannot price a
	 * basket. (Paper prices each entry alone, with its feed broker's margin: see {@link PlanInputs#margin}.)
	 */
	public BasketMargin basketMargin(long userId, String brokerCode, List<MarginOrder> orders) {
		BrokerSides.requireSide(brokerCode);
		Broker broker = sides.broker(brokerCode);
		try {
			return broker.account().basketMargin(userId, orders).orElse(null);
		} catch (BrokerDataException e) {
			throw PlanInputs.refusal(e);
		}
	}

	/** What a plan may choose at {@code brokerCode}: what the ticket offers. */
	public TradingDtos.BrokerChoices choices(String brokerCode) {
		BrokerSides.requireSide(brokerCode);
		Broker broker = sides.broker(brokerCode);
		BrokerProfile can = broker.profile();
		List<Product> products = Arrays.stream(Product.values()).filter(can.products()::contains).toList();
		Map<String, Product> defaults = new LinkedHashMap<>();
		for (Exchange exchange : Exchange.values()) {
			defaults.put(exchange.name(), broker.rules().defaultProduct(exchange.name() + ":X"));
		}
		String hours = intraday.describe(broker.code());
		String note = can.simulated() ? can.name() + " simulates regular orders valid for the day. " + hours
				: can.products().contains(Product.MIS) ? hours : null;
		return new TradingDtos.BrokerChoices(broker.code(), can.simulated(), products, defaults,
				Arrays.stream(EntryType.values()).filter(type -> can.orderTypes().contains(OrderType.of(type))).toList(),
				Arrays.stream(Variety.values()).filter(can.varieties()::contains).toList(),
				Arrays.stream(Validity.values()).filter(can.validities()::contains).toList(), note);
	}

	/**
	 * The plan with its choices filled in and checked against its broker, or a 400 that says why
	 * not. Nothing is decided for a plan whose orders the broker would refuse.
	 * <ul>
	 *   <li>product: the plan's, else the broker's default for the exchange (Zerodha: CNC for equity,
	 *       NRML otherwise); MIS is checked against today's intraday times by the engine</li>
	 *   <li>entry: REGULAR, AMO, ICEBERG or GTT (default REGULAR), validity DAY unless chosen. A GTT
	 *       entry (a broker with GTTs) is a LIMIT, not intraday, and its order is valid for the day it
	 *       fires; it waits at the broker for up to a year</li>
	 *   <li>stop, target and exit: regular DAY orders in the plan's product; the stop is SL-M, or SL where
	 *       the exchange takes no SL-M ({@code BrokerRules#stopType})</li>
	 * </ul>
	 */
	public PlanRequest resolve(PlanRequest request) {
		Broker broker = sides.broker(request.brokerCode());
		BrokerProfile can = broker.profile();
		EntryChoices asked = request.choices();
		Variety variety = asked.variety() == null ? Variety.REGULAR : asked.variety();
		Product product = asked.product() == null ? broker.rules().defaultProduct(request.instrument()) : asked.product();
		Validity validity = asked.validity() == null ? Validity.DAY : asked.validity();
		if ((validity == Validity.TTL) != (asked.validityMinutes() != null)) {
			throw new TradingException(TradingError.INVALID_CHOICES, validity == Validity.TTL
					? "A TTL entry needs its minutes." : "Minutes go with TTL validity only.");
		}
		if (variety == Variety.ICEBERG && asked.icebergLegs() == null) {
			throw new TradingException(TradingError.INVALID_CHOICES, "An iceberg entry needs its number of legs.");
		}
		if (variety == Variety.ICEBERG && request.quantity() != null
				&& request.quantity() < asked.icebergLegs()) {
			throw new TradingException(TradingError.ICEBERG_TOO_SMALL, "An iceberg order needs at least one unit per leg.");
		}
		if (variety == Variety.GTT) {
			if (broker.gtt().isEmpty() || !can.varieties().contains(Variety.GTT)) {
				throw new TradingException(TradingError.NOT_SUPPORTED_BY_BROKER, can.name() + " has no GTT"
						+ " orders. Choose a regular entry.");
			}
			if (request.entryType() != EntryType.LIMIT) {
				throw new TradingException(TradingError.GTT_NEEDS_LIMIT, "A GTT entry waits for its price: give it a limit"
						+ " entry price.");
			}
			if (product == Product.MIS) {
				throw new TradingException(TradingError.GTT_NOT_INTRADAY, "A GTT can wait for days, but an intraday (MIS)"
						+ " position must close the same day. Choose a delivery or carry-forward product.");
			}
			if (validity != Validity.DAY) {
				throw new TradingException(TradingError.INVALID_CHOICES, "A GTT's order is valid for the day it fires: choose"
						+ " DAY validity.");
			}
		}
		EntryChoices resolved = new EntryChoices(product, variety, validity, asked.validityMinutes(),
				variety == Variety.ICEBERG ? asked.icebergLegs() : null);
		OrderType entryType = OrderType.of(request.entryType());
		OrderType stopType = broker.rules().stopType(request.instrument());
		// A GTT places a regular limit order for the day when it fires: that is what the broker must accept.
		OrderOptions entry = variety == Variety.GTT ? OrderOptions.regular(product) : resolved.entryOptions(product);
		OrderOptions closing = OrderOptions.regular(product);
		Optional<String> refused = can.refusal(entryType, entry)
				.or(() -> can.refusal(stopType, closing))
				.or(() -> can.refusal(OrderType.LIMIT, closing))
				.or(() -> broker.rules().refusal(request.instrument(), entryType, entry))
				.or(() -> broker.rules().refusal(request.instrument(), stopType, closing));
		if (refused.isPresent()) {
			throw new TradingException(TradingError.NOT_SUPPORTED_BY_BROKER, refused.get());
		}
		return request.with(resolved);
	}

	/** Closes an open position at market. Always allowed: limits and the kill switch stop entries, never exits. */
	public PlanView exit(long userId, long planId) {
		TradePlan plan = views.read(userId, planId);
		if (expiries.stopped(plan, clock.instant())) {
			throw new TradingException(TradingError.CONTRACT_EXPIRED, plan.getInstrument() + " stopped trading at its"
					+ " expiry, so no exit can be placed: the position is settled at the exchange's settlement price"
					+ " (AlgoTrade does it from the verified close the day after, for contracts that settle on an NSE or"
					+ " BSE close; settle the others by hand).");
		}
		// A simulated broker fills the exit at its own price, so it needs one; a live broker prices it itself.
		Optional<Broker> simulated = sides.find(plan.getBrokerCode()).filter(b -> b.profile().simulated());
		if (simulated.isPresent() && simulated.get().prices().quote(userId, plan.getInstrument()).isEmpty()) {
			throw new TradingException(TradingError.NO_PRICE, "No price for " + plan.getInstrument()
					+ ": no live price came (log in to your broker for one) and none was typed.");
		}
		manager.exit(userId, planId);
		return views.fresh(userId, planId);
	}

	/**
	 * Settles an expired contract by hand at the settlement price given (the trader's own figure, from the
	 * exchange or the broker's contract note). Cash or delivery is the plan's snapshot's; {@code delivered}
	 * only says it for a contract whose snapshot has no rule, and may not contradict one that does.
	 */
	public PlanView settle(long userId, long planId, TradingDtos.SettleBody body) {
		manager.settle(userId, planId, com.algotrade.orderservice.broker.model.SettlementPrice.typed(body.price()),
				body.delivered(), true);
		return views.fresh(userId, planId);
	}

	/**
	 * New prices for a waiting or open plan, reviewed by the engine on the broker's price (see
	 * {@link DisciplineEngine#reviewChange}): a change may lower the risk, never raise it.
	 */
	public PlanView change(long userId, Set<String> roles, long planId, TradingDtos.ChangeBody body) {
		TradePlan plan = views.read(userId, planId);
		if (plan.isLeg()) {
			throw new TradingException(TradingError.STRATEGY_LEG, plan.getInstrument() + " is a leg of a strategy: its"
					+ " stop-loss and target are the strategy's.");
		}
		TradingRules rules = inputs.rules(userId, roles, plan.getBrokerCode());
		Live data = inputs.live(userId, plan.getBrokerCode(), plan.getInstrument());
		Quote quote = data == null ? inputs.paperQuote(userId, plan.getBrokerCode(), data, plan.getInstrument())
				: data.quote();
		Listing listing = data == null ? null : data.listing();
		PlanPrices asked = body.prices();
		Instant now = clock.instant();
		MarketSession session = market.session(plan.getInstrument(), data == null, now).orElse(null);
		manager.change(userId, planId, asked, body.clientKey(), quote == null ? null : quote.lastPrice(),
				current -> DisciplineEngine.reviewChange(new PlanChange(current.getSide(), current.getEntryType(),
						current.getStatus() == PlanStatus.OPEN, current.prices(), asked, current.getQuantity(),
						current.getRiskAmount(), current.isGttEntry(), current.units()),
						rules, quote, listing, session, now));
		return views.fresh(userId, planId);
	}

	/**
	 * Converts an open position's product: intraday (MIS) to the product it would be held overnight in
	 * (CNC for shares, NRML for futures and options), or back to MIS on the day it was opened, before
	 * intraday entries close. Its stop and target go back in the new product. What the new product sets
	 * aside beyond the old one must fit in the available margin (409 INSUFFICIENT_MARGIN).
	 */
	public PlanView convert(long userId, Set<String> roles, long planId, Product to) {
		TradePlan plan = views.read(userId, planId);
		TradingException blocked = conversions.blocked(plan, to, clock.instant());
		if (blocked != null) {
			throw blocked;
		}
		TradingRules rules = inputs.rules(userId, roles, plan.getBrokerCode());
		Live data = inputs.live(userId, plan.getBrokerCode(), plan.getInstrument());
		Quote quote = data == null ? inputs.paperQuote(userId, plan.getBrokerCode(), null, plan.getInstrument())
				: data.quote();
		BigDecimal needed = inputs.marginIn(userId, plan, to, data, quote);
		manager.convert(userId, planId, to, (current, account) -> {
			BigDecimal more = needed.subtract(current.getBlockedAmount());
			BigDecimal available = availableMargin(userId, current.getBrokerCode(), rules,
					account == null ? data.funds() : account.getCash());
			if (more.compareTo(available) > 0) {
				throw new TradingException(TradingError.INSUFFICIENT_MARGIN, "Holding " + current.getInstrument() + " as " + to
						+ " needs ₹" + needed + ", ₹" + more + " more than it uses now; the available margin is ₹"
						+ available.setScale(2, RoundingMode.HALF_UP) + ".");
			}
			return needed;
		});
		return views.fresh(userId, planId);
	}

	public PlanView cancel(long userId, long planId) {
		manager.cancel(userId, planId);
		return views.fresh(userId, planId);
	}

	/**
	 * {@code data} null: the paper broker, judged on {@code paperQuote} (read before, outside the
	 * transaction) and the paper account. {@code margin}: what the entry needs from the available margin.
	 * {@code on}: what the plan trades.
	 */
	private Decision decide(long userId, PaperAccount account, PlanRequest request, TradingRules rules, Live data,
			Quote paperQuote, Contract contract, Margin margin, PlanInstrument on) {
		BigDecimal cash = data == null ? account.getCash() : data.funds();
		Quote quote = data == null ? paperQuote : data.quote();
		AccountState state = inputs.state(userId, cash, request.brokerCode(), rules, on);
		Instant now = clock.instant();
		Intraday hours = request.choices().product() == Product.MIS
				? intraday.on(request.brokerCode(), request.instrument(), now).orElse(null) : null;
		return DisciplineEngine.decide(request, rules, state, quote, data == null ? null : data.listing(), hours,
				market.session(request.instrument(), data == null, now).orElse(null), contract, margin, now);
	}
}
