package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.discipline.Contract;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanPrices;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;

/**
 * A trade plan and the position it becomes. Its state changes only through the methods below,
 * which keep the lifecycle legal ({@link PlanStatus}): PENDING_ENTRY → OPEN → CLOSED, or a waiting
 * plan CANCELLED or FAILED. An illegal move is refused, never applied.
 */
@Entity
@Table(name = "trade_plans")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TradePlan {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private long userId;

	/** The option strategy it is a leg of ({@link OptionStrategy}); null: a plan of its own. */
	@Column(name = "strategy_id")
	private Long strategyId;

	@Column(name = "broker_code", nullable = false, length = 30)
	private String brokerCode;

	@Column(nullable = false, length = 50)
	private String instrument;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 5)
	private Side side;

	@Enumerated(EnumType.STRING)
	@Column(name = "entry_type", nullable = false, length = 10)
	private EntryType entryType;

	@Column(name = "entry_price", precision = 14, scale = 2)
	private BigDecimal entryPrice;

	/** The trigger of an SL or SL_M entry; null for the others. */
	@Column(name = "entry_trigger", precision = 14, scale = 2)
	private BigDecimal entryTrigger;

	/** Null for a leg of a strategy only, which has one stop-loss and target for all its legs; so is the target. */
	@Column(name = "stop_price", precision = 14, scale = 2)
	private BigDecimal stopPrice;

	@Column(name = "target_price", precision = 14, scale = 2)
	private BigDecimal targetPrice;

	/** The product of every order of the plan: an exit must close the same position. */
	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Product product;

	/** How the entry is placed (stop and target: one GTT held overnight at a broker with GTTs, else regular DAY orders; the exit: a regular DAY order). */
	@Enumerated(EnumType.STRING)
	@Column(name = "entry_variety", nullable = false, length = 10)
	private Variety entryVariety;

	@Enumerated(EnumType.STRING)
	@Column(name = "entry_validity", nullable = false, length = 5)
	private Validity entryValidity;

	@Column(name = "entry_validity_minutes")
	private Integer entryValidityMinutes;

	@Column(name = "iceberg_legs")
	private Integer icebergLegs;

	@Column(nullable = false)
	private int quantity;

	@Column(name = "risk_amount", nullable = false, precision = 16, scale = 2)
	private BigDecimal riskAmount;

	@Column(name = "blocked_amount", nullable = false, precision = 16, scale = 2)
	private BigDecimal blockedAmount;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 15)
	private PlanStatus status;

	@Column(name = "entry_fill_price", precision = 14, scale = 2)
	private BigDecimal entryFillPrice;

	@Column(name = "entry_filled_at")
	private Instant entryFilledAt;

	@Column(name = "exit_price", precision = 14, scale = 2)
	private BigDecimal exitPrice;

	@Enumerated(EnumType.STRING)
	@Column(name = "exit_reason", length = 10)
	private ExitReason exitReason;

	@Column(name = "closed_at")
	private Instant closedAt;

	@Column(name = "realized_pnl", precision = 16, scale = 2)
	private BigDecimal realizedPnl;

	/**
	 * Brokerage, taxes and fees of its fills (fill_charges), added as each fills. Null: not recorded
	 * (a plan from before charges were kept, or a fill no rate covered), so the net result is unknown.
	 */
	@Column(name = "charges", precision = 16, scale = 2)
	private BigDecimal charges;

	/** Exchange units per quantity (MCX, CDS, BCD), as decided; 1 for everything else. Every rupee figure counts it. */
	@Column(nullable = false, precision = 14, scale = 4)
	private BigDecimal multiplier = BigDecimal.ONE;

	// A future's or option's snapshot from its broker's list, taken when the plan is made ({@link #snapshot()});
	// all null for shares.

	/** Whose list it was taken from (paper: its price feed's). */
	@Column(name = "snapshot_broker", length = 20)
	private String snapshotBroker;

	@Column(name = "snapshot_at")
	private Instant snapshotAt;

	@Column(length = 40)
	private String underlying;

	/** CE, PE or FUT. */
	@Column(name = "instrument_type", length = 3)
	private String instrumentType;

	@Column(name = "expiry")
	private LocalDate expiry;

	/** Null for a future. */
	@Column(precision = 14, scale = 4)
	private BigDecimal strike;

	@Column(name = "lot_size")
	private Integer lotSize;

	/** Null when the list gave no rule (settled by hand). */
	@Enumerated(EnumType.STRING)
	@Column(name = "settlement_type", length = 8)
	private SettlementType settlementType;

	/** The NSE or BSE instrument whose close it settles on; null: settled by hand. */
	@Column(name = "settlement_spot", length = 60)
	private String settlementSpot;

	/** The company's sector, or the index a contract is on; null when nothing said. */
	@Column(length = 60)
	private String sector;

	/** How soon after the entry fills its stop must be at the broker (the trader's rule then); null: no limit. */
	@Column(name = "stop_within_seconds")
	private Integer stopWithinSeconds;

	/** The stop must be at the broker by then, or the position is closed; null once it is there (or was never due). */
	@Column(name = "stop_due_at")
	private Instant stopDueAt;

	/** The client's idempotency key: the same key never makes a second plan. */
	@Column(name = "client_key", length = 64)
	private String clientKey;

	@Column(name = "status_message", length = 300)
	private String statusMessage;

	/** Closing: the stop and target are being cancelled before the exit order goes. */
	@Column(name = "exit_requested_at")
	private Instant exitRequestedAt;

	@Enumerated(EnumType.STRING)
	@Column(name = "exit_requested_why", length = 10)
	private ExitReason exitRequestedWhy;

	/** A conversion of the position to this product is on its way (null: none). */
	@Enumerated(EnumType.STRING)
	@Column(name = "convert_to", length = 10)
	private Product convertTo;

	/** What the position sets aside once it is in {@link #convertTo}. */
	@Column(name = "convert_margin", precision = 16, scale = 2)
	private BigDecimal convertMargin;

	@Column(name = "convert_requested_at")
	private Instant convertRequestedAt;

	/** Sent to the broker: the position is without its stop and target until the conversion settles. */
	@Column(name = "convert_sent_at")
	private Instant convertSentAt;

	@Column(name = "convert_lookups", nullable = false)
	private int convertLookups;

	@Column(name = "convert_next_check_at")
	private Instant convertNextCheckAt;

	/** The last price the plan was decided at (a GTT is sent with it). */
	@Column(name = "judged_price", precision = 14, scale = 4)
	private BigDecimal judgedPrice;

	/** The instrument's tick, when known (a GTT stop's limit is rounded to it). */
	@Column(name = "tick_size", precision = 10, scale = 4)
	private BigDecimal tickSize;

	@ElementCollection
	@CollectionTable(name = "plan_checks", joinColumns = @JoinColumn(name = "plan_id"))
	@OrderColumn(name = "seq")
	private List<PlanCheck> checks = new ArrayList<>();

	@Version
	private long version;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** A plan as decided: PENDING_ENTRY with its sized quantity if approved, else REJECTED. */
	public static TradePlan decided(long userId, PlanRequest request, Decision decision, Instant now) {
		return decided(userId, request, decision, null, now);
	}

	/** @param clientKey the client's idempotency key, or null */
	public static TradePlan decided(long userId, PlanRequest request, Decision decision, String clientKey,
			Instant now) {
		TradePlan plan = new TradePlan();
		plan.clientKey = clientKey;
		plan.userId = userId;
		plan.brokerCode = request.brokerCode();
		plan.instrument = request.instrument();
		plan.side = request.side();
		plan.entryType = request.entryType();
		plan.entryPrice = request.entryPrice();
		plan.entryTrigger = request.entryTrigger();
		plan.stopPrice = request.stopPrice();
		plan.targetPrice = request.targetPrice();
		// PlanService resolves the choices first; a request without them is a regular CNC DAY entry.
		OrderOptions entry = request.choices().entryOptions(Product.CNC);
		plan.product = entry.product();
		plan.entryVariety = entry.variety();
		plan.entryValidity = entry.validity();
		plan.entryValidityMinutes = entry.validityMinutes();
		plan.icebergLegs = entry.icebergLegs();
		plan.quantity = decision.quantity();
		plan.multiplier = decision.multiplier();
		plan.riskAmount = decision.riskAmount();
		plan.status = decision.approved() ? PlanStatus.PENDING_ENTRY : PlanStatus.REJECTED;
		plan.blockedAmount = decision.approved() ? decision.blockedAmount() : BigDecimal.ZERO;
		decision.checks().forEach(c -> plan.checks.add(PlanCheck.of(c)));
		plan.createdAt = now;
		plan.charges = BigDecimal.ZERO;
		plan.updatedAt = now;
		return plan;
	}

	/** Makes it a leg of a strategy, opened and closed with the others. */
	void partOf(long strategyId) {
		this.strategyId = strategyId;
	}

	/** Its share of what its strategy risks. */
	void riskShare(BigDecimal amount, Instant now) {
		riskAmount = amount;
		updatedAt = now;
	}

	/** Whether it is a leg of a strategy: it has no stop or target of its own. */
	public boolean isLeg() {
		return strategyId != null;
	}

	/** Keeps what was known when it was made. */
	void keep(PlanFacts facts) {
		judgedPrice = facts.judgedPrice();
		tickSize = facts.tickSize();
		sector = facts.sector();
		stopWithinSeconds = facts.stopWithinSeconds();
		snapshot(facts.snapshot());
	}

	/**
	 * Keeps a future's or option's snapshot (null: shares) as the plan is made, so it is settled at expiry
	 * from what the list said then. Taken once: a plan's snapshot never changes.
	 */
	private void snapshot(InstrumentSnapshot snapshot) {
		if (snapshot == null) {
			return;
		}
		if (snapshotAt != null) {
			throw new IllegalStateException("Plan " + id + " already has its instrument snapshot");
		}
		this.snapshotBroker = snapshot.broker();
		this.snapshotAt = snapshot.takenAt();
		this.underlying = snapshot.underlying();
		this.instrumentType = snapshot.instrumentType();
		this.expiry = snapshot.expiry();
		this.strike = snapshot.strike();
		this.lotSize = snapshot.lotSize();
		this.settlementType = snapshot.settlement();
		this.settlementSpot = snapshot.settlementSpot();
	}

	/** Its contract as the broker's list gave it when the plan was made; empty for shares. */
	public Optional<InstrumentSnapshot> snapshot() {
		return snapshotAt == null ? Optional.empty()
				: Optional.of(new InstrumentSnapshot(snapshotBroker, snapshotAt, underlying, instrumentType, expiry, strike,
						lotSize == null ? 1 : lotSize, settlementType, settlementSpot));
	}

	/**
	 * The exchange settled the open position at its expiry: closed at {@code value} a unit (an option's
	 * intrinsic value, a future's settlement price), with no order. A pending exit or conversion ends.
	 *
	 * @return the realized profit
	 */
	public BigDecimal settle(BigDecimal value, Instant now) {
		if (status != PlanStatus.OPEN) {
			throw new TradingException(TradingError.NOT_OPEN, "Only an open position settles at expiry; plan " + id + " is "
					+ status + ".");
		}
		convertEnded(now);
		return close(value, ExitReason.EXPIRED, now);
	}

	/**
	 * Starts converting the open position to {@code to}: its stop and target come off first.
	 *
	 * @param margin what the position sets aside in {@code to}
	 */
	public void requestConvert(Product to, BigDecimal margin, Instant now) {
		if (status != PlanStatus.OPEN) {
			throw new TradingException(TradingError.NOT_OPEN, "Only an open position can be converted; plan " + id + " is "
					+ status + ".");
		}
		if (exitRequestedAt != null) {
			throw new TradingException(TradingError.EXIT_IN_PROGRESS, "Plan " + id + " is being closed.");
		}
		if (convertRequestedAt != null) {
			throw new TradingException(TradingError.CONVERT_IN_PROGRESS, "Plan " + id + " is already being converted.");
		}
		if (to == product) {
			throw new TradingException(TradingError.SAME_PRODUCT, "The position is " + product + " already.");
		}
		convertTo = to;
		convertMargin = margin;
		convertRequestedAt = now;
		updatedAt = now;
	}

	public boolean isConvertRequested() {
		return convertRequestedAt != null;
	}

	/** The conversion went to the broker (its outcome is not known yet). */
	public boolean isConvertSent() {
		return convertSentAt != null;
	}

	/** The conversion is being sent; if no answer comes, the broker's positions are read at {@code check}. */
	public void convertSending(Instant check, Instant now) {
		convertSentAt = now;
		convertNextCheckAt = check;
		updatedAt = now;
	}

	public void convertLookedUp(Instant next, Instant now) {
		convertLookups++;
		convertNextCheckAt = next;
		updatedAt = now;
	}

	public void convertCheckAt(Instant next, Instant now) {
		convertNextCheckAt = next;
		updatedAt = now;
	}

	/**
	 * The broker re-booked the position: it is in the new product now, with that product's margin set aside.
	 *
	 * @return how much more is set aside (negative: less)
	 */
	public BigDecimal converted(Instant now) {
		BigDecimal before = blockedAmount;
		product = convertTo;
		blockedAmount = convertMargin == null ? before : convertMargin; // null: asked for before margins were kept
		clearConvert(now);
		return blockedAmount.subtract(before);
	}

	/** The conversion did not happen (refused, dropped for an exit, or never arrived). */
	public void convertEnded(Instant now) {
		clearConvert(now);
	}

	private void clearConvert(Instant now) {
		convertTo = null;
		convertMargin = null;
		convertRequestedAt = null;
		convertSentAt = null;
		convertLookups = 0;
		convertNextCheckAt = null;
		updatedAt = now;
	}

	/** What the sector limit counts it under: its sector, or what its contract is on; null when neither is known. */
	public String sectorOrUnderlying() {
		return sector != null ? sector : underlying;
	}

	/** Its entry waits at the broker as a GTT. */
	public boolean isGttEntry() {
		return entryVariety == Variety.GTT;
	}

	public void entryFilled(BigDecimal price, Instant now) {
		move(PlanStatus.OPEN);
		entryFillPrice = price;
		entryFilledAt = now;
		stopDueAt = stopWithinSeconds == null ? null : now.plusSeconds(stopWithinSeconds);
		updatedAt = now;
	}

	/** Its stop is at the broker. */
	void stopPlaced(Instant now) {
		stopDueAt = null;
		updatedAt = now;
	}

	/** A fill's charges ({@code amount} null: not recorded, and then the plan's total is unknown for good). */
	public void addCharges(BigDecimal amount, Instant now) {
		charges = amount == null || charges == null ? null : charges.add(amount);
		updatedAt = now;
	}

	/** Its full contract value at its entry (at the strike, for an option), whatever it sets aside; null without a price. */
	public BigDecimal contractValue() {
		BigDecimal price = entryFillPrice != null ? entryFillPrice : entryJudgedAt();
		return price == null && strike == null ? null
				: new Contract(units(), null, null, null, strike).contractValue(price).multiply(BigDecimal.valueOf(quantity))
						.setScale(2, RoundingMode.HALF_UP);
	}

	/** What it was bought or sold for (a waiting entry: at the price it waits for), multiplier included. */
	public BigDecimal entryValue() {
		BigDecimal price = entryFillPrice != null ? entryFillPrice : entryJudgedAt();
		return price == null ? blockedAmount
				: price.multiply(BigDecimal.valueOf(quantity)).multiply(units()).setScale(2, RoundingMode.HALF_UP);
	}

	/** The multiplier to count with (1 for a row from before it was kept). */
	public BigDecimal units() {
		return multiplier == null ? BigDecimal.ONE : multiplier;
	}

	/** The realized profit after charges; null while open, or when the charges are not recorded. */
	public BigDecimal getNetPnl() {
		return realizedPnl == null || charges == null ? null : realizedPnl.subtract(charges);
	}

	/** What the filled position makes at {@code price}, before charges (negative: loses). */
	public BigDecimal profitAt(BigDecimal price) {
		BigDecimal move = side == Side.LONG ? price.subtract(entryFillPrice) : entryFillPrice.subtract(price);
		return move.multiply(BigDecimal.valueOf(quantity)).multiply(units()).setScale(2, RoundingMode.HALF_UP);
	}

	/** @return the realized profit (negative: loss) */
	public BigDecimal close(BigDecimal price, ExitReason why, Instant now) {
		move(PlanStatus.CLOSED);
		realizedPnl = profitAt(price);
		exitPrice = price;
		exitReason = why;
		stopDueAt = null;
		closedAt = now;
		updatedAt = now;
		return realizedPnl;
	}

	public void cancel(Instant now) {
		move(PlanStatus.CANCELLED);
		closedAt = now;
		updatedAt = now;
	}

	/** The entry never reached the market: refused by the broker, or never sent. */
	public void failed(String message, Instant now) {
		move(PlanStatus.FAILED);
		statusMessage = message == null ? null : message.length() > 300 ? message.substring(0, 300) : message;
		closedAt = now;
		updatedAt = now;
	}

	/** Starts closing an open position; the exit order follows once its stop and target are gone. */
	public void requestExit(ExitReason why, Instant now) {
		if (status != PlanStatus.OPEN) {
			throw new TradingException(TradingError.NOT_OPEN, "Only an open position can be exited; plan " + id + " is "
					+ status + ".");
		}
		if (exitRequestedAt != null) {
			throw new TradingException(TradingError.EXIT_IN_PROGRESS, "Plan " + id + " is already being closed.");
		}
		exitRequestedAt = now;
		exitRequestedWhy = why;
		updatedAt = now;
	}

	public boolean isExitRequested() {
		return exitRequestedAt != null;
	}

	/** The exit order failed; the position is open as before and can be exited again. */
	public void exitFailed(Instant now) {
		exitRequestedAt = null;
		exitRequestedWhy = null;
		updatedAt = now;
	}

	public PlanPrices prices() {
		return new PlanPrices(entryPrice, entryTrigger, stopPrice, targetPrice);
	}

	/** Its entry still waits for a price of its own (a limit, a trigger). */
	private boolean entryWaits() {
		return status == PlanStatus.PENDING_ENTRY && entryType.waits();
	}

	/** The price a waiting entry is judged at; null for a market entry. */
	private BigDecimal entryJudgedAt() {
		return entryType.judgedAt(entryPrice, entryTrigger, null);
	}

	/**
	 * New prices (null: unchanged). The risk follows the stop: from the fill once open, from the entry's own
	 * price while waiting (a market entry keeps the risk it was approved with); a waiting entry sets aside
	 * what it set aside before, in proportion to its new price (a margin follows the price).
	 *
	 * @return the money set aside that is no longer needed (paper gives it back), never negative
	 */
	public BigDecimal changePrices(PlanPrices asked, Instant now) {
		BigDecimal before = entryJudgedAt();
		PlanPrices after = asked.over(prices());
		if (entryWaits()) {
			entryPrice = after.entry();
			entryTrigger = after.trigger();
		}
		stopPrice = after.stop();
		targetPrice = after.target();
		BigDecimal basis = status == PlanStatus.OPEN ? entryFillPrice : entryJudgedAt();
		if (basis != null) {
			BigDecimal perUnit = side == Side.LONG ? basis.subtract(stopPrice) : stopPrice.subtract(basis);
			riskAmount = perUnit.max(BigDecimal.ZERO).multiply(BigDecimal.valueOf(quantity)).multiply(units())
					.setScale(2, RoundingMode.HALF_UP);
		}
		BigDecimal freed = BigDecimal.ZERO;
		if (entryWaits() && before != null && before.signum() > 0 && entryJudgedAt().compareTo(before) < 0) {
			BigDecimal kept = blockedAmount.multiply(entryJudgedAt()).divide(before, 2, RoundingMode.HALF_UP);
			freed = blockedAmount.subtract(kept).max(BigDecimal.ZERO);
			blockedAmount = blockedAmount.subtract(freed);
		}
		updatedAt = now;
		return freed;
	}

	/** How the entry order is placed. */
	public OrderOptions entryOptions() {
		return new OrderOptions(entryVariety, product, entryValidity, entryValidityMinutes, null, icebergLegs);
	}

	/** Stop, target and exit: regular orders, valid for the day, in the plan's product. */
	public OrderOptions closingOptions() {
		return OrderOptions.regular(product);
	}

	/** The side of the entry order. */
	public OrderSide entrySide() {
		return OrderSide.entering(side);
	}

	private void move(PlanStatus next) {
		if (!status.canMoveTo(next)) {
			throw new TradingException(TradingError.PLAN_STATE, "Plan " + id + " is " + status + "; it cannot become "
					+ next + ".");
		}
		status = next;
	}
}
