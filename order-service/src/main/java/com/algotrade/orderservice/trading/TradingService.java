package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.BrokerData;
import com.algotrade.orderservice.broker.BrokerAdapter;
import com.algotrade.orderservice.broker.BrokerCapabilities;
import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.Brokers;
import com.algotrade.orderservice.broker.EntryChoices;
import com.algotrade.orderservice.broker.GttBroker;
import com.algotrade.orderservice.broker.OrderOptions;
import com.algotrade.orderservice.broker.Product;
import com.algotrade.orderservice.broker.Validity;
import com.algotrade.orderservice.broker.Variety;
import com.algotrade.orderservice.discipline.AccountState;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.DisciplineEngine;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Intraday;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.discipline.Listing;
import com.algotrade.orderservice.discipline.PlanChange;
import com.algotrade.orderservice.instruments.InstrumentService;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.discipline.TradingRules;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.killswitch.KillSwitch;
import com.algotrade.orderservice.killswitch.KillSwitchService;
import com.algotrade.orderservice.killswitch.KillSwitchView;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.paper.PaperExchange;
import com.algotrade.orderservice.paper.PaperPriceBook.PaperPrice;
import com.algotrade.orderservice.paper.PaperPeriods;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.charges.ChargesService;
import com.algotrade.orderservice.contracts.ContractSpecs;
import com.algotrade.orderservice.settings.SettingsService;
import com.algotrade.orderservice.trading.TradingDtos.AccountView;
import com.algotrade.orderservice.trading.TradingDtos.EventView;
import com.algotrade.orderservice.trading.TradingDtos.PlanList;
import com.algotrade.orderservice.trading.TradingDtos.PlanView;
import com.algotrade.orderservice.trading.TradingDtos.PriceItem;
import com.algotrade.orderservice.trading.TradingDtos.StatusView;

/**
 * Trade plans for the API: the discipline engine's decisions, the views, the kill switch and the
 * paper account. Orders themselves belong to the {@link OrderManager}; methods that reach it carry
 * no transaction at all, because an order must be committed before the broker is called. They read
 * through {@link #read}, a short transaction of its own: a read made in one scope with the manager's
 * work would be served from that scope's persistence context, as it was before the work ran.
 * <p>
 * A plan for a live broker (ZERODHA) is judged on that broker's data: its last price and the funds
 * free there ({@link BrokerData}). They are read before the user's lock is taken, so no broker call
 * runs inside a database transaction; without them nothing is decided (no login: 409, broker not
 * answering: 503).
 */
@Service
public class TradingService {

	public static final String PAPER = PaperExchange.CODE;
	private static final EnumSet<PlanStatus> ACTIVE = EnumSet.of(PlanStatus.PENDING_ENTRY, PlanStatus.OPEN);

	private final SettingsService settings;
	private final AccountStateService states;
	private final PaperAccounts accounts;
	private final PaperPrices prices;
	private final PaperExchange paper;
	private final InstrumentService instruments;
	private final OrderManager manager;
	private final KillSwitchService killSwitches;
	private final TradePlanRepository plans;
	private final BrokerOrderRepository orders;
	private final OrderEventRepository events;
	private final Clock clock;
	private final TransactionTemplate read;
	private final TransactionTemplate write;
	private final Map<String, BrokerData> live;
	private final Brokers brokers;
	private final IntradayHours intraday;
	private final GttTriggerRepository gtts;
	private final AccountLocks locks;
	private final PaperPeriods periods;
	private final ChargesService charges;
	private final ContractSpecs contracts;
	/** Plans whose multiplier mismatch was logged already (once each). */
	private final Set<Long> multiplierAlerts = java.util.concurrent.ConcurrentHashMap.newKeySet();
	private static final org.slf4j.Logger MISMATCH_LOG = org.slf4j.LoggerFactory.getLogger(TradingService.class);

	/** The entry varieties a plan may use; CO and AUCTION do not fit a plan (see {@link #resolve}). */
	static final List<Variety> PLAN_VARIETIES = List.of(Variety.REGULAR, Variety.AMO, Variety.ICEBERG, Variety.GTT);
	private static final List<String> EXCHANGES = List.of("NSE", "BSE", "NFO", "BFO", "MCX", "CDS", "BCD");

	public TradingService(SettingsService settings, AccountStateService states, PaperAccounts accounts,
			PaperPrices prices, PaperExchange paper, OrderManager manager, KillSwitchService killSwitches,
			TradePlanRepository plans, BrokerOrderRepository orders, OrderEventRepository events, Clock clock,
			PlatformTransactionManager transactionManager, List<BrokerData> brokerData, Brokers brokers,
			InstrumentService instruments, IntradayHours intraday, GttTriggerRepository gtts, AccountLocks locks,
			PaperPeriods periods, ChargesService charges, ContractSpecs contracts) {
		this.contracts = contracts;
		this.periods = periods;
		this.charges = charges;
		this.locks = locks;
		this.intraday = intraday;
		this.gtts = gtts;
		this.brokers = brokers;
		this.instruments = instruments;
		this.settings = settings;
		this.states = states;
		this.accounts = accounts;
		this.prices = prices;
		this.paper = paper;
		this.manager = manager;
		this.killSwitches = killSwitches;
		this.plans = plans;
		this.orders = orders;
		this.events = events;
		this.clock = clock;
		this.read = new TransactionTemplate(transactionManager);
		this.read.setReadOnly(true);
		this.write = new TransactionTemplate(transactionManager);
		this.live = brokerData.stream().collect(Collectors.toUnmodifiableMap(BrokerData::code, d -> d));
	}

	/**
	 * Where plans can go on the bound side: PAPER on paper, each live broker that is switched on in
	 * live. With no side bound, both (PAPER first).
	 */
	public List<String> brokers() {
		TradingMode mode = ModeContext.current().orElse(null);
		Stream<String> paperSide = mode == TradingMode.LIVE ? Stream.empty() : Stream.of(PAPER);
		Stream<String> liveSide = mode == TradingMode.PAPER ? Stream.empty() : live.keySet().stream().sorted();
		return Stream.concat(paperSide, liveSide).toList();
	}

	/**
	 * The broker a request names, upper-cased and checked against the bound side; none named: the
	 * side's own (PAPER on paper, the first live broker in live).
	 */
	public String brokerFor(String asked) {
		if (asked == null || asked.isBlank()) {
			TradingMode mode = ModeContext.current().orElse(TradingMode.PAPER);
			if (mode == TradingMode.PAPER) {
				return PAPER;
			}
			return live.keySet().stream().sorted().findFirst().orElseThrow(
					() -> TradingException.invalid("BROKER_NOT_AVAILABLE", "No live broker is switched on here."));
		}
		String code = asked.trim().toUpperCase(Locale.ROOT);
		requireSide(code);
		return code;
	}

	/**
	 * The broker whose instrument list (and prices) an account uses: a live broker its own, paper
	 * its price feed's ({@code app.paper.price-feed}; null when none is set). Checked like
	 * {@link #brokerFor}.
	 */
	public String listBroker(String asked) {
		String code = brokerFor(asked);
		return PAPER.equals(code) ? prices.feedCode() : code;
	}

	/**
	 * The mode safety check: a broker of the other side is refused (409 MODE_MISMATCH), so a paper
	 * screen can never place, read or change anything live, nor a live one anything on paper.
	 */
	public static void requireSide(String brokerCode) {
		TradingMode bound = ModeContext.current().orElse(null);
		if (bound == null || brokerCode == null || brokerCode.isBlank()) {
			return; // no side bound, or no broker named (refused on its own as BROKER_NOT_AVAILABLE)
		}
		if (bound != TradingMode.of(brokerCode)) {
			throw TradingException.conflict("MODE_MISMATCH", bound == TradingMode.PAPER
					? brokerCode.trim().toUpperCase(Locale.ROOT) + " is live trading, but you are working on paper. Switch to live first."
					: "PAPER is paper trading, but you are working on live. Switch to paper first.");
		}
	}

	// ---------------------------------------------------------------- plans

	/** What the engine would decide, without placing anything (the ticket's live preview). */
	public Decision check(long userId, Set<String> roles, PlanRequest asked) {
		requireSide(asked.brokerCode());
		PlanRequest request = resolve(asked);
		TradingRules rules = rulesFor(userId, roles, request.brokerCode());
		Live data = liveData(userId, request.brokerCode(), request.instrument());
		Quote paperQuote = paperQuote(userId, data, request.instrument());
		Contract contract = contracts.contract(request.brokerCode(), request.instrument());
		return write.execute(status -> decide(userId, data == null ? accounts.locked(userId) : null, request, rules,
				data, paperQuote, contract));
	}

	/**
	 * Decides the plan; an approved plan sets its money aside and sends its entry. The same
	 * {@code clientKey} again returns the first plan, placing nothing.
	 */
	public PlanView submit(long userId, Set<String> roles, PlanRequest asked, String clientKey) {
		requireSide(asked.brokerCode());
		PlanRequest request = resolve(asked);
		TradingRules rules = rulesFor(userId, roles, request.brokerCode());
		Live data = liveData(userId, request.brokerCode(), request.instrument());
		BigDecimal judged = data == null || data.quote() == null ? null : data.quote().lastPrice();
		BigDecimal tick = data != null && data.listing() instanceof Listing.Listed listed ? listed.tickSize() : null;
		Quote paperQuote = paperQuote(userId, data, request.instrument());
		Contract contract = contracts.contract(request.brokerCode(), request.instrument());
		long planId = manager.submit(userId, request, clientKey, judged, tick,
				account -> decide(userId, account, request, rules, data, paperQuote, contract));
		return freshView(userId, planId);
	}

	/** The plan with its choices filled in and checked against its broker (see {@link #resolve}). */
	public PlanRequest resolved(PlanRequest asked) {
		return resolve(asked);
	}

	/** Money free for new positions: the paper account's cash, or the live broker's funds. */
	public BigDecimal freeFunds(long userId, String brokerCode) {
		requireSide(brokerCode);
		Live data = liveData(userId, brokerCode, null);
		return data != null ? data.funds() : write.execute(status -> accounts.locked(userId).getCash());
	}

	/**
	 * The margin a live broker blocks for {@code orders} together, or null when it cannot price a
	 * basket. (Paper has no margin: its entries set aside their full value.)
	 */
	public com.algotrade.orderservice.broker.BasketMargin basketMargin(long userId, String brokerCode,
			List<com.algotrade.orderservice.broker.MarginOrder> orders) {
		requireSide(brokerCode);
		BrokerData data = live.get(brokerCode);
		if (data == null) {
			throw TradingException.invalid("BROKER_NOT_AVAILABLE", brokerCode + " is not switched on here.");
		}
		try {
			return data.basketMargin(userId, orders).orElse(null);
		} catch (BrokerDataException e) {
			if (e.reason() == BrokerDataException.Reason.NOT_LOGGED_IN) {
				throw TradingException.conflict("BROKER_LOGIN_REQUIRED", e.getMessage());
			}
			throw TradingException.unavailable("BROKER_DATA_UNAVAILABLE", e.getMessage());
		}
	}

	/** What a plan may choose at {@code brokerCode}: what the ticket offers. */
	public TradingDtos.BrokerChoices choices(String brokerCode) {
		requireSide(brokerCode);
		BrokerAdapter adapter = adapter(brokerCode);
		BrokerCapabilities can = adapter.capabilities();
		List<Product> products = java.util.Arrays.stream(Product.values())
				.filter(can.products()::contains)
				.toList();
		Map<String, Product> defaults = new java.util.LinkedHashMap<>();
		EXCHANGES.forEach(exchange -> defaults.put(exchange, adapter.defaultProduct(exchange + ":X")));
		String note = can.simulated()
				? "Paper simulates regular orders valid for the day. " + intraday.describe()
				: can.products().contains(Product.MIS) ? intraday.describe() : null;
		return new TradingDtos.BrokerChoices(adapter.code(), can.simulated(), products, defaults,
				PLAN_VARIETIES.stream().filter(can.varieties()::contains).toList(),
				java.util.Arrays.stream(Validity.values()).filter(can.validities()::contains).toList(), note);
	}

	/**
	 * The plan with its choices filled in and checked against its broker, or a 400 that says why
	 * not. Nothing is decided for a plan whose orders the broker would refuse.
	 * <ul>
	 *   <li>product: the plan's, else the broker's default for the exchange (Zerodha: CNC for equity,
	 *       NRML otherwise); MIS is checked against today's intraday times by the engine</li>
	 *   <li>entry: REGULAR, AMO, ICEBERG or GTT (default REGULAR), validity DAY unless chosen. A GTT
	 *       entry (a broker with GTTs) is a LIMIT, not intraday, and its order is valid for the day it
	 *       fires; it waits at the broker for up to a year. A cover
	 *       order brings its own stop at the broker, and an auction order sells holdings into an
	 *       exchange auction: neither can be a plan's entry</li>
	 *   <li>stop, target and exit: regular DAY orders in the plan's product</li>
	 * </ul>
	 */
	PlanRequest resolve(PlanRequest request) {
		BrokerAdapter adapter = adapter(request.brokerCode());
		BrokerCapabilities can = adapter.capabilities();
		EntryChoices asked = request.choices();
		Variety variety = asked.variety() == null ? Variety.REGULAR : asked.variety();
		if (!PLAN_VARIETIES.contains(variety)) {
			throw TradingException.invalid("VARIETY_NOT_FOR_PLANS", "A plan's entry is REGULAR, AMO, ICEBERG or GTT. A cover"
					+ " order brings its own stop at the broker and an auction order sells holdings into an exchange"
					+ " auction: neither fits a plan.");
		}
		Product product = asked.product() == null ? adapter.defaultProduct(request.instrument()) : asked.product();
		Validity validity = asked.validity() == null ? Validity.DAY : asked.validity();
		if ((validity == Validity.TTL) != (asked.validityMinutes() != null)) {
			throw TradingException.invalid("INVALID_CHOICES", validity == Validity.TTL
					? "A TTL entry needs its minutes." : "Minutes go with TTL validity only.");
		}
		if (variety == Variety.ICEBERG && asked.icebergLegs() == null) {
			throw TradingException.invalid("INVALID_CHOICES", "An iceberg entry needs its number of legs.");
		}
		if (variety == Variety.ICEBERG && request.quantity() != null
				&& request.quantity() < asked.icebergLegs()) {
			throw TradingException.invalid("ICEBERG_TOO_SMALL", "An iceberg order needs at least one unit per leg.");
		}
		if (variety == Variety.GTT) {
			if (!(adapter instanceof GttBroker) || !can.varieties().contains(Variety.GTT)) {
				throw TradingException.invalid("NOT_SUPPORTED_BY_BROKER", brokerName(adapter.code()) + " has no GTT"
						+ " orders. Choose a regular entry.");
			}
			if (request.entryType() != EntryType.LIMIT) {
				throw TradingException.invalid("GTT_NEEDS_LIMIT", "A GTT entry waits for its price: give it a limit"
						+ " entry price.");
			}
			if (product == Product.MIS) {
				throw TradingException.invalid("GTT_NOT_INTRADAY", "A GTT can wait for days, but an intraday (MIS)"
						+ " position must close the same day. Choose a delivery or carry-forward product.");
			}
			if (validity != Validity.DAY) {
				throw TradingException.invalid("INVALID_CHOICES", "A GTT's order is valid for the day it fires: choose"
						+ " DAY validity.");
			}
		}
		EntryChoices resolved = new EntryChoices(product, variety, validity, asked.validityMinutes(),
				variety == Variety.ICEBERG ? asked.icebergLegs() : null);
		OrderType entryType = request.entryType() == EntryType.MARKET ? OrderType.MARKET : OrderType.LIMIT;
		// A GTT places a regular limit order for the day when it fires: that is what the broker must accept.
		OrderOptions entry = variety == Variety.GTT ? OrderOptions.regular(product) : resolved.entryOptions(product);
		OrderOptions closing = OrderOptions.regular(product);
		String name = brokerName(adapter.code());
		java.util.Optional<String> refused = can.refusal(name, entryType, entry)
				.or(() -> can.refusal(name, OrderType.SL_M, closing))
				.or(() -> can.refusal(name, OrderType.LIMIT, closing))
				.or(() -> adapter.refusal(request.instrument(), entryType, entry))
				.or(() -> adapter.refusal(request.instrument(), OrderType.SL_M, closing));
		if (refused.isPresent()) {
			throw TradingException.invalid("NOT_SUPPORTED_BY_BROKER", refused.get());
		}
		return request.with(resolved);
	}

	private BrokerAdapter adapter(String brokerCode) {
		String code = brokerCode == null ? "" : brokerCode.trim().toUpperCase(Locale.ROOT);
		return brokers.find(code).orElseThrow(
				() -> TradingException.invalid("BROKER_NOT_AVAILABLE", code + " is not switched on here."));
	}

	private static String brokerName(String code) {
		return Brokers.name(code);
	}

	/** Closes an open position at market. Always allowed: limits and the kill switch stop entries, never exits. */
	public PlanView exit(long userId, long planId) {
		TradePlan plan = read.execute(status -> plan0(userId, planId));
		if (PAPER.equals(plan.getBrokerCode()) && prices.quote(userId, plan.getInstrument()).isEmpty()) {
			throw TradingException.conflict("NO_PRICE", "No price for " + plan.getInstrument()
					+ ": no live price came (log in to your broker for one) and none was typed.");
		}
		manager.exit(userId, planId);
		return freshView(userId, planId);
	}

	/**
	 * New prices for a waiting or open plan, reviewed by the engine on the broker's price (see
	 * {@link DisciplineEngine#reviewChange}): a change may lower the risk, never raise it.
	 */
	public PlanView change(long userId, Set<String> roles, long planId, TradingDtos.ChangeBody body) {
		TradePlan plan = read.execute(status -> plan0(userId, planId));
		TradingRules rules = rulesFor(userId, roles, plan.getBrokerCode());
		Live data = liveData(userId, plan.getBrokerCode(), plan.getInstrument());
		Quote quote = data == null ? prices.quote(userId, plan.getInstrument()).orElse(null) : data.quote();
		Listing listing = data == null ? null : data.listing();
		manager.change(userId, planId, body.entryPrice(), body.stopPrice(), body.targetPrice(), body.clientKey(),
				quote == null ? null : quote.lastPrice(),
				current -> DisciplineEngine.reviewChange(new PlanChange(current.getSide(), current.getEntryType(),
						current.getStatus() == PlanStatus.OPEN, current.getEntryPrice(), current.getEntryFillPrice(),
						current.getStopPrice(), current.getTargetPrice(), current.getQuantity(), current.getRiskAmount(),
						current.getBlockedAmount(), body.entryPrice(), body.stopPrice(), body.targetPrice(),
						current.isGttEntry(), current.units()),
						rules, quote, listing, clock.instant()));
		return freshView(userId, planId);
	}

	/**
	 * Converts an open position's product: intraday (MIS) to the product it would be held overnight in
	 * (CNC for shares, NRML for futures and options), or back to MIS on the day it was opened, before
	 * intraday entries close. Its stop and target go back in the new product.
	 */
	public PlanView convert(long userId, long planId, Product to) {
		TradePlan plan = read.execute(status -> plan0(userId, planId));
		TradingException blocked = convertBlock(plan, to, clock.instant());
		if (blocked != null) {
			throw blocked;
		}
		manager.convert(userId, planId, to);
		return freshView(userId, planId);
	}

	/** Why {@code plan} cannot become {@code to} now (null: it can). */
	private TradingException convertBlock(TradePlan plan, Product to, Instant now) {
		if (plan.getStatus() != PlanStatus.OPEN) {
			return TradingException.conflict("NOT_OPEN", "Only an open position can be converted; this one is "
					+ plan.getStatus() + ".");
		}
		if (to == plan.getProduct()) {
			return TradingException.invalid("SAME_PRODUCT", "The position is " + to + " already.");
		}
		if (to != Product.MIS && plan.getProduct() != Product.MIS) {
			return TradingException.invalid("CONVERT_NOT_ALLOWED", "Only an intraday (MIS) position converts to "
					+ to + "; this one is " + plan.getProduct() + ".");
		}
		BrokerAdapter adapter = brokers.find(plan.getBrokerCode()).orElse(null);
		if (adapter == null) {
			return TradingException.invalid("BROKER_NOT_AVAILABLE", plan.getBrokerCode() + " is not switched on here.");
		}
		if (to != Product.MIS && to != adapter.defaultProduct(plan.getInstrument())) {
			return TradingException.invalid("CONVERT_NOT_ALLOWED", plan.getInstrument() + " is held overnight as "
					+ adapter.defaultProduct(plan.getInstrument()) + ", not " + to + ".");
		}
		BrokerCapabilities can = adapter.capabilities();
		OrderOptions options = OrderOptions.regular(to);
		java.util.Optional<String> refused = can.refusal(brokerName(adapter.code()), OrderType.LIMIT, options)
				.or(() -> adapter.refusal(plan.getInstrument(), OrderType.LIMIT, options));
		if (refused.isPresent()) {
			return TradingException.invalid("NOT_SUPPORTED_BY_BROKER", refused.get());
		}
		Intraday hours = intraday.on(plan.getInstrument(), now).orElse(null);
		if (to == Product.MIS) {
			Instant dayStart = LocalDate.ofInstant(now, clock.getZone()).atStartOfDay(clock.getZone()).toInstant();
			if (plan.getEntryFilledAt() == null || plan.getEntryFilledAt().isBefore(dayStart)) {
				return TradingException.invalid("CONVERT_NOT_ALLOWED", "Only a position opened today can become"
						+ " intraday (MIS).");
			}
			if (hours == null || !now.isBefore(hours.entriesUntil())) {
				return TradingException.invalid("CONVERT_TOO_LATE", "Intraday entries are closed for "
						+ plan.getInstrument() + " now, so it cannot become MIS.");
			}
		} else if (hours != null && !now.isBefore(hours.exitAt())) {
			return TradingException.invalid("CONVERT_TOO_LATE", "The intraday position is being squared off; it is"
					+ " too late to convert it.");
		}
		return null;
	}

	/** The products {@code plan} can be converted to now (none while it is closing or converting). */
	private List<Product> convertTargets(TradePlan plan, Instant now) {
		if (plan.isExitRequested() || plan.isConvertRequested()) {
			return List.of();
		}
		Product to = plan.getProduct() == Product.MIS
				? brokers.find(plan.getBrokerCode()).map(a -> a.defaultProduct(plan.getInstrument())).orElse(null)
				: Product.MIS;
		return to != null && convertBlock(plan, to, now) == null ? List.of(to) : List.of();
	}

	/**
	 * Open positions. AlgoTrade's own are its open plans (every one of them in {@code brokerCode},
	 * or at every broker when null), valued at the last price. A live broker's own list is read too:
	 * it shows positions made outside AlgoTrade as well, marked as not managed here.
	 */
	public TradingDtos.PositionsView positions(long userId, String brokerCode) {
		String code = brokerCode == null || brokerCode.isBlank() ? null : brokerFor(brokerCode);
		Instant now = clock.instant();
		record Read(List<TradePlan> open, Map<Long, List<BrokerOrder>> orders, Map<Long, List<GttTrigger>> gtts) {}
		Read found = read.execute(status -> {
			List<TradePlan> open = plans.findByUserIdAndStatusInOrderByIdDesc(userId, EnumSet.of(PlanStatus.OPEN))
					.stream().filter(p -> code == null || code.equals(p.getBrokerCode())).toList();
			List<Long> ids = open.stream().map(TradePlan::getId).toList();
			return new Read(open,
					ids.isEmpty() ? Map.of() : orders.findByPlanIdInOrderById(ids).stream()
							.collect(Collectors.groupingBy(BrokerOrder::getPlanId)),
					ids.isEmpty() ? Map.of() : gtts.findByPlanIdInOrderById(ids).stream()
							.collect(Collectors.groupingBy(GttTrigger::getPlanId)));
		});
		Map<String, BigDecimal> last = new java.util.HashMap<>();
		String priceError = null;
		Map<String, List<String>> liveInstruments = found.open().stream()
				.filter(p -> !PAPER.equals(p.getBrokerCode()))
				.collect(Collectors.groupingBy(TradePlan::getBrokerCode,
						Collectors.mapping(TradePlan::getInstrument, Collectors.toList())));
		List<String> paperInstruments = found.open().stream().filter(p -> PAPER.equals(p.getBrokerCode()))
				.map(TradePlan::getInstrument).distinct().toList();
		if (!paperInstruments.isEmpty()) {
			PaperPrices.Read read = prices.read(userId, paperInstruments);
			read.prices().forEach((instrument, q) -> last.put(PAPER + "|" + instrument, q.lastPrice()));
			priceError = read.note();
		}
		for (var entry : liveInstruments.entrySet()) {
			BrokerData data = live.get(entry.getKey());
			if (data == null) {
				continue;
			}
			try {
				data.dayQuotes(userId, entry.getValue().stream().distinct().toList())
						.forEach((instrument, q) -> last.put(entry.getKey() + "|" + instrument, q.lastPrice()));
			} catch (BrokerDataException e) {
				priceError = e.getMessage();
			}
		}
		List<TradingDtos.OwnPosition> own = found.open().stream().map(p -> {
			BigDecimal price = last.get(p.getBrokerCode() + "|" + p.getInstrument());
			BigDecimal pnl = price == null || p.getEntryFillPrice() == null ? null
					: price.subtract(p.getEntryFillPrice()).multiply(BigDecimal.valueOf(p.getQuantity())).multiply(p.units())
							.multiply(BigDecimal.valueOf(p.getSide() == Side.LONG ? 1 : -1)).setScale(2, java.math.RoundingMode.HALF_UP);
			return new TradingDtos.OwnPosition(p.getId(), p.getBrokerCode(), p.getInstrument(), p.getSide(),
					p.getProduct(), p.getQuantity(), p.getEntryFillPrice(), price, pnl, p.getStopPrice(),
					p.getTargetPrice(), protection(found.orders().getOrDefault(p.getId(), List.of()),
							found.gtts().getOrDefault(p.getId(), List.of())),
					p.getConvertTo(), p.isExitRequested(), convertTargets(p, now), p.getEntryFilledAt());
		}).toList();
		List<TradingDtos.BrokerPositionView> theirs = List.of();
		String brokerError = null;
		if (code != null && !PAPER.equals(code)) {
			BrokerData data = live.get(code);
			if (data == null) {
				throw TradingException.invalid("BROKER_NOT_AVAILABLE", code + " is not switched on here.");
			}
			try {
				Set<String> managed = own.stream().map(o -> o.instrument() + "|" + o.product())
						.collect(Collectors.toSet());
				theirs = data.positions(userId).stream()
						.map(b -> new TradingDtos.BrokerPositionView(b.instrument(), b.product(), b.quantity(),
								b.averagePrice(), b.lastPrice(), b.pnl(), b.overnight(),
								managed.contains(b.instrument() + "|" + b.product()), b.multiplier()))
						.toList();
			} catch (BrokerDataException e) {
				brokerError = e.getMessage();
			}
		}
		List<String> warnings = new java.util.ArrayList<>();
		for (TradePlan p : found.open()) {
			theirs.stream().filter(b -> b.instrument().equals(p.getInstrument()) && b.multiplier() != null
					&& b.multiplier().compareTo(p.units()) != 0).findFirst().ifPresent(b -> {
						String text = Brokers.name(p.getBrokerCode()) + " counts " + p.getInstrument() + " as "
								+ b.multiplier().stripTrailingZeros().toPlainString() + " units a quantity; plan " + p.getId()
								+ " was decided with " + p.units().stripTrailingZeros().toPlainString()
								+ ": its risk and P&L are off. Fix the multiplier in contracts.";
						warnings.add(text);
						if (multiplierAlerts.add(p.getId())) {
							MISMATCH_LOG.warn("Contract multiplier mismatch for user {}: {}", p.getUserId(), text);
						}
					});
		}
		return new TradingDtos.PositionsView(now, own, theirs, brokerError, priceError, List.copyOf(warnings));
	}

	private static TradingDtos.Protection protection(List<BrokerOrder> planOrders, List<GttTrigger> planGtts) {
		boolean gtt = planGtts.stream().anyMatch(g -> g.getRole() == GttTrigger.Role.PROTECT
				&& EnumSet.of(GttTrigger.State.PENDING_SEND, GttTrigger.State.UNKNOWN, GttTrigger.State.ACTIVE)
						.contains(g.getState()));
		if (gtt) {
			return TradingDtos.Protection.GTT;
		}
		boolean stop = planOrders.stream().anyMatch(o -> o.getRole() == OrderRole.STOP
				&& EnumSet.of(OrderStatus.PENDING_SEND, OrderStatus.UNKNOWN, OrderStatus.OPEN).contains(o.getStatus()));
		return stop ? TradingDtos.Protection.ORDERS : TradingDtos.Protection.NONE;
	}

	/** The shares in a live broker's demat account (paper has none). */
	public TradingDtos.HoldingsView holdings(long userId, String brokerCode) {
		String code = brokerFor(brokerCode);
		Instant now = clock.instant();
		if (PAPER.equals(code)) {
			return new TradingDtos.HoldingsView(now, List.of(), null);
		}
		BrokerData data = live.get(code);
		if (data == null) {
			throw TradingException.invalid("BROKER_NOT_AVAILABLE", code + " is not switched on here.");
		}
		try {
			return new TradingDtos.HoldingsView(now, data.holdings(userId), null);
		} catch (BrokerDataException e) {
			return new TradingDtos.HoldingsView(now, List.of(), e.getMessage());
		}
	}

	public PlanView cancel(long userId, long planId) {
		manager.cancel(userId, planId);
		return freshView(userId, planId);
	}

	@Transactional(readOnly = true)
	public PlanView plan(long userId, long planId) {
		return view(plan0(userId, planId));
	}

	@Transactional(readOnly = true)
	public List<PlanView> plans(long userId, PlanList which) {
		List<TradePlan> found = switch (which) {
			case OPEN -> plans.findByUserIdAndStatusInOrderByIdDesc(userId, ACTIVE);
			case RECENT -> plans.findByUserIdOrderByIdDesc(userId, Limit.of(50));
			case TODAY -> {
				Instant dayStart = LocalDate.ofInstant(clock.instant(), clock.getZone()).atStartOfDay(clock.getZone())
						.toInstant();
				yield plans.findByUserIdOrderByIdDesc(userId, Limit.of(200)).stream()
						.filter(p -> p.getStatus().isActive() || !p.getCreatedAt().isBefore(dayStart)
								|| (p.getClosedAt() != null && !p.getClosedAt().isBefore(dayStart)))
						.toList();
			}
		};
		List<Long> ids = found.stream().map(TradePlan::getId).toList();
		Map<Long, List<BrokerOrder>> byPlan = found.isEmpty() ? Map.of()
				: orders.findByPlanIdInOrderById(ids).stream().collect(Collectors.groupingBy(BrokerOrder::getPlanId));
		Map<Long, List<GttTrigger>> gttsByPlan = found.isEmpty() ? Map.of()
				: gtts.findByPlanIdInOrderById(ids).stream().collect(Collectors.groupingBy(GttTrigger::getPlanId));
		return found.stream().map(p -> PlanView.of(p, byPlan.getOrDefault(p.getId(), List.of()),
				gttsByPlan.getOrDefault(p.getId(), List.of()))).toList();
	}

	/** The order book: today's orders (in the trading zone) and older ones still live, newest first. */
	@Transactional(readOnly = true)
	public List<TradingDtos.BookOrder> orders(long userId) {
		Instant dayStart = LocalDate.ofInstant(clock.instant(), clock.getZone()).atStartOfDay(clock.getZone())
				.toInstant();
		List<BrokerOrder> found = orders.book(userId, dayStart,
				EnumSet.of(OrderStatus.PENDING_SEND, OrderStatus.UNKNOWN, OrderStatus.OPEN), Limit.of(500));
		Map<Long, TradePlan> byId = found.isEmpty() ? Map.of()
				: plans.findAllById(found.stream().map(BrokerOrder::getPlanId).distinct().toList()).stream()
						.collect(Collectors.toMap(TradePlan::getId, p -> p));
		return found.stream().filter(o -> byId.containsKey(o.getPlanId()))
				.map(o -> TradingDtos.BookOrder.of(o, byId.get(o.getPlanId()))).toList();
	}

	/** One order's journal: every state it went through, with the broker's words. */
	@Transactional(readOnly = true)
	public List<EventView> orderEvents(long userId, long orderId) {
		orders.findByIdAndUserId(orderId, userId)
				.orElseThrow(() -> TradingException.notFound("ORDER_NOT_FOUND", "No order " + orderId));
		return events.findByOrderIdAndUserIdOrderById(orderId, userId).stream().map(EventView::of).toList();
	}

	/** The user's GTTs, newest first: live ones and the last that fired, ended or were deleted. */
	@Transactional(readOnly = true)
	public List<TradingDtos.GttView> gtts(long userId) {
		return gtts.findByUserIdOrderByIdDesc(userId, Limit.of(50)).stream().map(TradingDtos.GttView::of).toList();
	}

	@Transactional(readOnly = true)
	public List<EventView> events(long userId, long planId) {
		plan0(userId, planId);
		return events.findByPlanIdAndUserIdOrderById(planId, userId).stream().map(EventView::of).toList();
	}

	/** Rebuilds the plan from its journal alone and compares with the tables. */
	@Transactional(readOnly = true)
	public TradingDtos.JournalCheck journalCheck(long userId, long planId) {
		TradePlan plan = plan0(userId, planId);
		JournalReplay.Replayed replayed = JournalReplay.replay(events.findByPlanIdAndUserIdOrderById(planId, userId));
		List<String> differences = JournalReplay.differences(replayed, plan, orders.findByPlanIdOrderById(planId));
		return new TradingDtos.JournalCheck(differences.isEmpty(), replayed.planStatus(), differences);
	}

	/**
	 * The discipline status at one broker of the bound side and its account: the paper account, or a
	 * live broker's funds (no starting capital there). No broker named: the side's own.
	 */
	public StatusView status(long userId, Set<String> roles, String brokerCode) {
		String broker = brokerFor(brokerCode);
		TradingRules rules = rulesFor(userId, roles, broker);
		Live data = liveData(userId, broker, null);
		return write.execute(tx -> {
			PaperAccount account = data == null ? accounts.locked(userId) : null;
			BigDecimal cash = data == null ? account.getCash() : data.funds();
			AccountState state = states.stateOf(userId, cash, broker, rules.dailyLossPerBroker() ? broker : null, null)
					.withKillSwitch(killSwitches.activeReason(userId, broker));
			AccountView view = data == null ? accountView(account, state)
					: new AccountView(null, state.cash(), state.capital());
			return new StatusView(DisciplineEngine.status(rules, state, clock.instant()), view,
					killSwitches.view(userId, broker));
		});
	}

	// ---------------------------------------------------------------- kill switch

	/*
	 * A user's switches: ALL stops everything (paper and every live broker), PAPER the paper account,
	 * a live broker's code (ZERODHA) that account. They work across both sides, so these run with no
	 * side bound and enter each side the switch covers.
	 */

	/**
	 * Stops new entries on {@code scope} (null: ALL) for this user now, and cancels the entries still
	 * waiting there.
	 */
	public KillSwitchView engageKillSwitch(long userId, String scope, String reason) {
		String target = scope(scope);
		killSwitches.engage(userId, target, reason, userId);
		String why = reason == null || reason.isBlank() ? "kill switch" : reason.trim();
		String broker = KillSwitch.ALL.equals(target) ? null : target;
		for (TradingMode mode : sidesOf(target)) {
			ModeContext.run(mode, () -> manager.cancelWaitingEntries(userId, broker, why));
		}
		return killSwitches.view(userId, target);
	}

	@Transactional(readOnly = true)
	public KillSwitchView killSwitch(long userId, String scope) {
		return killSwitches.view(userId, scope(scope));
	}

	/**
	 * Off at once for PAPER. A live account's switch, and ALL (which covers live), wait until the next
	 * day when pre-commitment holds the user on live (an admin's setting for their role, or a lock);
	 * else off at once.
	 */
	public KillSwitchView releaseKillSwitch(long userId, Set<String> roles, String scope) {
		String target = scope(scope);
		boolean held = !PAPER.equals(target) && settings.precommitted(userId, roles);
		killSwitches.release(userId, target, userId, !held);
		return killSwitches.view(userId, target);
	}

	/**
	 * The platform switch (admin): new entries stop for everyone, paper and live; waiting entries are
	 * cancelled on both sides.
	 */
	public KillSwitchView engagePlatformKillSwitch(long adminId, String reason) {
		killSwitches.engage(KillSwitch.PLATFORM, KillSwitch.ALL, reason, adminId);
		String why = "platform kill switch" + (reason == null || reason.isBlank() ? "" : " (" + reason.trim() + ")");
		for (TradingMode mode : TradingMode.values()) {
			ModeContext.run(mode, () -> {
				for (Long userId : manager.usersWithWaitingEntries()) {
					manager.cancelWaitingEntries(userId, null, why);
				}
			});
		}
		return platformView();
	}

	public KillSwitchView releasePlatformKillSwitch(long adminId) {
		killSwitches.release(KillSwitch.PLATFORM, KillSwitch.ALL, adminId, true);
		return platformView();
	}

	@Transactional(readOnly = true)
	public KillSwitchView platformView() {
		KillSwitchView v = killSwitches.view(KillSwitch.PLATFORM, KillSwitch.ALL);
		return new KillSwitchView(KillSwitch.ALL, v.on(), v.reason(), v.engagedAt(), v.releaseAt(), v.platformOn(),
				v.platformReason(), false, List.of());
	}

	/** ALL (none named), PAPER, or a live broker switched on here; else 400 UNKNOWN_SCOPE. */
	private String scope(String asked) {
		String scope = asked == null || asked.isBlank() ? KillSwitch.ALL : asked.trim().toUpperCase(Locale.ROOT);
		if (!KillSwitch.ALL.equals(scope) && !PAPER.equals(scope) && !live.containsKey(scope)) {
			throw TradingException.invalid("UNKNOWN_SCOPE", "A kill switch is for ALL, PAPER or a live broker switched"
					+ " on here (" + String.join(", ", live.keySet().stream().sorted().toList()) + ").");
		}
		return scope;
	}

	private static List<TradingMode> sidesOf(String scope) {
		return KillSwitch.ALL.equals(scope) ? List.of(TradingMode.values()) : List.of(TradingMode.of(scope));
	}

	// ---------------------------------------------------------------- paper account and prices

	@Transactional
	public AccountView resetAccount(long userId, BigDecimal startingCapital) {
		locks.lock(userId);
		PaperAccount account = accounts.locked(userId);
		if (!plans.findByUserIdAndStatusInOrderByIdDesc(userId, ACTIVE).isEmpty()) {
			throw TradingException.conflict("POSITIONS_OPEN", "Close or cancel every open plan before resetting the account.");
		}
		periods.reset(account, startingCapital); // the old period and its trades are kept
		account.reset(startingCapital, clock.instant());
		return new AccountView(account.getStartingCapital(), account.getCash(), account.getCash());
	}

	/** Every run of the paper account, newest first, with its results (the current one's as of now). */
	@Transactional
	public List<PaperPeriods.PeriodView> paperPeriods(long userId) {
		locks.lock(userId);
		return periods.list(accounts.locked(userId));
	}

	/** The trader's paper slippage, in percent (0: off). */
	@Transactional
	public TradingDtos.SlippageView slippage(long userId) {
		locks.lock(userId);
		return new TradingDtos.SlippageView(accounts.locked(userId).getSlippagePercent());
	}

	/** Sets how much worse than the price paper market and stop orders fill (0 to 1%; 0: off). */
	@Transactional
	public TradingDtos.SlippageView setSlippage(long userId, BigDecimal percent) {
		locks.lock(userId);
		PaperAccount account = accounts.locked(userId);
		account.slippage(percent, clock.instant());
		return new TradingDtos.SlippageView(account.getSlippagePercent());
	}

	/** What each fill of the plan paid, as recorded when it filled, and the corrections since (same-day netting). */
	public com.algotrade.orderservice.charges.PlanChargesView planCharges(long userId, long planId) {
		return read.execute(status -> {
			TradePlan plan = plan0(userId, planId);
			return new com.algotrade.orderservice.charges.PlanChargesView(
					charges.ofPlan(planId).stream().map(com.algotrade.orderservice.charges.FillChargeView::of).toList(),
					charges.adjustmentsOfPlan(planId).stream().map(com.algotrade.orderservice.charges.ChargeAdjustmentView::of)
							.toList(),
					plan.getCharges());
		});
	}

	/** The trader's paper prices, each marked with where it came from (the live feed, or TYPED). */
	public List<PaperPrice> prices(long userId) {
		return prices.book().all(userId);
	}

	/**
	 * Typed prices, the fallback for when no live price comes (not logged in to the feed's broker):
	 * the trader's own paper orders they reach fill, and each fill is reported. An instrument the
	 * live feed priced in the last {@link PaperPrices#LIVE_FOR} is refused (409 LIVE_PRICE), so
	 * paper results stay honest; nothing is set then.
	 */
	public List<PaperPrice> updatePrices(long userId, List<PriceItem> items) {
		List<PriceItem> named = items.stream()
				.map(item -> new PriceItem(Instruments.normalize(item.instrument()), item.price())).toList();
		for (PriceItem item : named) {
			prices.liveNow(userId, item.instrument()).ifPresent(live -> {
				throw TradingException.conflict("LIVE_PRICE", item.instrument() + " has a live price from "
						+ Brokers.name(live.source()) + " (" + live.lastPrice().toPlainString()
						+ "): typed prices are only for when no live price comes.");
			});
		}
		List<PaperPrice> updated = named.stream()
				.map(item -> prices.book().typed(userId, item.instrument(), item.price())).toList();
		for (PaperPrice price : updated) {
			paper.onPrice(userId, price.instrument(), price.lastPrice());
		}
		return updated;
	}

	// ---------------------------------------------------------------- helpers

	/**
	 * {@code data} null: the paper broker, judged on {@code paperQuote} (read before, outside the
	 * transaction) and the paper account.
	 */
	private Decision decide(long userId, PaperAccount account, PlanRequest request, TradingRules rules, Live data,
			Quote paperQuote, Contract contract) {
		BigDecimal cash = data == null ? account.getCash() : data.funds();
		Quote quote = data == null ? paperQuote : data.quote();
		AccountState state = states.stateOf(userId, cash, request.brokerCode(),
				rules.dailyLossPerBroker() ? request.brokerCode() : null, request.instrument())
				.withKillSwitch(killSwitches.activeReason(userId, request.brokerCode()));
		Instant now = clock.instant();
		Intraday hours = request.choices().product() == Product.MIS
				? intraday.on(request.instrument(), now).orElse(null) : null;
		return DisciplineEngine.decide(request, rules, state, quote, data == null ? null : data.listing(), hours, contract,
				now);
	}

	/** A live broker's price and free funds, and what its instrument list says about the instrument. */
	private record Live(Quote quote, BigDecimal funds, Listing listing) {}

	/** For paper ({@code data} null): the trader's paper price now, read before any transaction. */
	private Quote paperQuote(long userId, Live data, String instrument) {
		return data == null ? prices.quote(userId, instrument).orElse(null) : null;
	}

	/**
	 * Null for the paper broker. For a live one: its data now, or a refusal that says why.
	 *
	 * @param instrument null: no price needed (the status screen)
	 */
	private Live liveData(long userId, String brokerCode, String instrument) {
		if (PAPER.equals(brokerCode)) {
			return null;
		}
		BrokerData data = live.get(brokerCode);
		if (data == null) {
			throw TradingException.invalid("BROKER_NOT_AVAILABLE", brokerCode + " is not switched on here.");
		}
		try {
			Quote quote = instrument == null ? null : data.quote(userId, instrument).orElse(null);
			BigDecimal funds = data.availableFunds(userId, instrument);
			return new Live(quote, funds, instruments.listing(userId, brokerCode, instrument));
		} catch (BrokerDataException e) {
			if (e.reason() == BrokerDataException.Reason.NOT_LOGGED_IN) {
				throw TradingException.conflict("BROKER_LOGIN_REQUIRED", e.getMessage());
			}
			throw TradingException.unavailable("BROKER_DATA_UNAVAILABLE", e.getMessage());
		}
	}

	/**
	 * The rules binding the user at {@code brokerCode}, on that broker's side: on paper their own paper
	 * values, else their roles'; on live the admin's locks, else their own live values, else their
	 * roles'. Until an
	 * admin has set every rule for the user's role, nothing can be checked or placed (409 RULES_NOT_SET).
	 */
	private TradingRules rulesFor(long userId, Set<String> roles, String brokerCode) {
		Map<String, String> values = settings.resolvedForTrader(userId, roles, TradingMode.of(brokerCode), brokerCode);
		List<String> missing = TradingRules.KEYS.stream().filter(key -> values.get(key) == null).toList();
		if (!missing.isEmpty()) {
			throw TradingException.conflict("RULES_NOT_SET", "Your trading rules are not set yet ("
					+ String.join(", ", settings.labels(missing))
					+ "). An admin sets them for your role in Trading defaults.");
		}
		return TradingRules.from(values::get);
	}

	/** The plan as the database has it now, after the manager's work. */
	private PlanView freshView(long userId, long planId) {
		return read.execute(status -> view(plan0(userId, planId)));
	}

	private TradePlan plan0(long userId, long planId) {
		return plans.findByIdAndUserId(planId, userId)
				.orElseThrow(() -> TradingException.notFound("PLAN_NOT_FOUND", "No plan " + planId));
	}

	private PlanView view(TradePlan plan) {
		return PlanView.of(plan, orders.findByPlanIdOrderById(plan.getId()), gtts.findByPlanIdOrderById(plan.getId()));
	}

	private static AccountView accountView(PaperAccount account, AccountState state) {
		return new AccountView(account.getStartingCapital(), account.getCash(), state.capital());
	}

}
